package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class FractionalScaleTest {
    private val sent = ArrayList<Event>()
    private val server = WaylandServer("/tmp/unused", NoopWindowHooks).apply { updateOutput(OutputInfo(1220, 2712, 3, 70, 150)) }
    private val client = Client(server, -1, sent::add)
    private val surface = client.register(Surface(client, 20, 4))
    private val manager = client.register(FractionalScaleManagerResource(client, 11, 1))

    private fun argsOf(vararg ints: Int): Args {
        val buf = ByteBuffer.allocate(ints.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        ints.forEach(buf::putInt)
        return Args(buf, ArrayDeque()).apply { reset(0, ints.size * 4) }
    }

    private fun words(event: Event) = ByteBuffer.wrap(event.bytes).order(ByteOrder.LITTLE_ENDIAN)

    private fun scales(id: Int) = sent.map(::words).filter { it.getInt(0) == id && it.getShort(4).toInt() == 0 }.map { it.getInt(8) }

    @Test
    fun aProgramStartsWithTheScreensScale() {
        manager.request(1, argsOf(30, surface.id))
        assertEquals(listOf(360), scales(30))
    }

    @Test
    fun aFractionalProgramStaysInNormalUnitsWhicheverObjectComesFirst() {
        val viewporter = client.register(ViewporterResource(client, 12, 1))
        viewporter.request(1, argsOf(31, surface.id))
        assertTrue(client.pixelUnits)
        manager.request(1, argsOf(30, surface.id))
        assertFalse(client.pixelUnits)
        viewporter.request(1, argsOf(32, surface.id))
        assertFalse(client.pixelUnits)
    }

    @Test
    fun aNewScaleIsToldOnce() {
        val scale = client.register(FractionalScaleResource(client, 30, 1, surface))
        listOf(360, 360, 292, 292, 360).forEach(scale::prefer)
        assertEquals(listOf(360, 292, 360), scales(30))
    }

    @Test
    fun aSecondScaleForASurfaceIsAnError() {
        manager.request(1, argsOf(30, surface.id))
        sent.clear()
        manager.request(1, argsOf(31, surface.id))
        assertNull(client.get<FractionalScaleResource>(31))
        assertEquals(listOf(1, manager.id, 0), words(sent.first()).let { listOf(it.getInt(0), it.getInt(8), it.getInt(12)) })
    }

    @Test
    fun aShrunkWindowStillFits() {
        assertEquals(listOf(360, 240, 292, 1), listOf(3f, 2f, 2.44f, 0f).map(::fractionalScale))
        for (width in 407..2000) {
            val drawn = width * scaleOf(fractionalScale(3 * fitScale(width * 3, 100, 1220, 2712)))
            assertTrue("$width is $drawn wide", drawn <= 1220.05f && drawn > 1220 - width / 100f)
        }
    }
}
