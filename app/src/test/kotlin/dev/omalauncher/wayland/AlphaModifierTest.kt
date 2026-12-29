package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class AlphaModifierTest {
    private val sent = ArrayList<Event>()
    private val client = Client(WaylandServer("/tmp/unused", QuietHooks), -1, sent::add)
    private val surface = client.register(Surface(client, 20, 4))
    private val manager = client.register(AlphaModifierResource(client, 11, 1))

    private fun argsOf(vararg ints: Int): Args {
        val buf = ByteBuffer.allocate(ints.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        ints.forEach(buf::putInt)
        return Args(buf, ArrayDeque()).apply { reset(0, ints.size * 4) }
    }

    private fun Surface.commit() = request(6, argsOf())

    private fun modifier(id: Int): SurfaceAlphaResource {
        manager.request(1, argsOf(id, surface.id))
        return client.get<SurfaceAlphaResource>(id)!!
    }

    private fun assertError(
        objectId: Int,
        code: Int,
    ) {
        val error = ByteBuffer.wrap(sent.first().bytes).order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(listOf(1, objectId, code), listOf(error.getInt(0), error.getInt(8), error.getInt(12)))
    }

    @Test
    fun theFactorCountsFromTheNextCommitUntilTheObjectIsGone() {
        val modifier = modifier(12)
        modifier.request(1, argsOf(Int.MIN_VALUE))
        assertEquals(255, surface.alpha)
        surface.commit()
        assertEquals(128, surface.alpha)
        surface.commit()
        assertEquals(128, surface.alpha)

        modifier.request(0, argsOf())
        assertEquals(128, surface.alpha)
        surface.commit()
        assertEquals(255, surface.alpha)
    }

    @Test
    fun aSynchronisedSubsurfaceFadesWithItsParentsCommit() {
        val parent = client.register(Surface(client, 21, 4))
        client.register(Subsurface(client, 22, surface, parent))
        modifier(12).request(1, argsOf(0))
        surface.commit()
        assertEquals(255, surface.alpha)
        parent.commit()
        assertEquals(0, surface.alpha)
    }

    @Test
    fun aSecondModifierForASurfaceIsAnErrorUnlessTheFirstIsGone() {
        modifier(12).request(0, argsOf())
        modifier(13)
        sent.clear()
        manager.request(1, argsOf(14, surface.id))
        assertNull(client.get<SurfaceAlphaResource>(14))
        assertError(manager.id, 0)
    }

    @Test
    fun aFactorForADestroyedSurfaceIsAnError() {
        val modifier = modifier(12)
        surface.request(0, argsOf())
        sent.clear()
        modifier.request(1, argsOf(5))
        assertError(modifier.id, 0)
    }

    @Test
    fun aSinglePixelBufferIsOnePixelOfTheColour() {
        client.register(SinglePixelBufferManagerResource(client, 30, 1)).request(1, argsOf(31, -1, 0, 0, -1))
        val buffer = client.get<BufferResource>(31)
        assertNotNull(buffer)
        assertEquals(1 to 1, buffer!!.width to buffer.height)
        assertFalse(buffer.opaque)
        buffer.request(0, argsOf())
        assertTrue(client.get<BufferResource>(31) == null)
    }

    @Test
    fun coloursArePremultipliedAndNeverBrighterThanTheirAlpha() {
        assertEquals("ff0000ff", "%08x".format(premultipliedAbgr(-1, 0, 0, -1)))
        assertEquals("80004080", "%08x".format(premultipliedAbgr(Int.MIN_VALUE, 0x40000000, 0, Int.MIN_VALUE)))
        assertEquals("80000080", "%08x".format(premultipliedAbgr(-1, 0, 0, Int.MIN_VALUE)))
        assertEquals(listOf(0, 0, 255), listOf(fractionToByte(0), fractionToByte(1), fractionToByte(-1)))
    }
}

private object QuietHooks : WindowManagerHooks {
    override fun toplevelCreated(toplevel: XdgToplevel) = Unit

    override fun toplevelMapped(toplevel: XdgToplevel) = Unit

    override fun toplevelDestroyed(toplevel: XdgToplevel) = Unit

    override fun toplevelDrew(toplevel: XdgToplevel) = Unit

    override fun clientUnitsChanged(client: Client) = Unit

    override fun toplevelLimitsChanged(toplevel: XdgToplevel) = Unit
}
