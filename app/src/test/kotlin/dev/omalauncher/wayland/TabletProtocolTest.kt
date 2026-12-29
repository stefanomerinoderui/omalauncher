package dev.omalauncher.wayland

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.atan2
import kotlin.math.sin
import kotlin.math.sqrt

class TabletProtocolTest {
    private data class WireMsg(
        val objectId: Int,
        val opcode: Int,
        val payload: ByteBuffer,
    )

    private fun decode(event: Event): WireMsg {
        val buf = ByteBuffer.wrap(event.bytes, 0, event.size).order(ByteOrder.LITTLE_ENDIAN)
        val id = buf.int
        val word = buf.int
        return WireMsg(id, word and 0xffff, buf.slice().order(ByteOrder.LITTLE_ENDIAN))
    }

    private fun argsOf(vararg ints: Int): Args {
        val buf = ByteBuffer.allocate(ints.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        ints.forEach(buf::putInt)
        return Args(buf, ArrayDeque()).apply { reset(0, ints.size * 4) }
    }

    @Test
    fun stylusTiltInvertsAndroidTouchInputMapperMath() {
        fun androidAxes(
            txDeg: Double,
            tyDeg: Double,
        ): Pair<Float, Float> {
            val sx = sin(txDeg * PI / 180.0)
            val sy = sin(tyDeg * PI / 180.0)
            val sz = sqrt((1.0 - sx * sx - sy * sy).coerceAtLeast(0.0))
            return acos(sz).toFloat() to atan2(-sx, sy).toFloat()
        }

        val cases = listOf(0.0 to 0.0, 30.0 to 0.0, -25.0 to 0.0, 0.0 to 20.0, 0.0 to -35.0, 18.0 to -22.0)
        for ((tx, ty) in cases) {
            val (tilt, orientation) = androidAxes(tx, ty)
            val (gotX, gotY) = stylusTiltDegrees(tilt, orientation)
            assertEquals("tiltX for ($tx, $ty)", tx.toFloat(), gotX, 0.05f)
            assertEquals("tiltY for ($tx, $ty)", ty.toFloat(), gotY, 0.05f)
        }
    }

    @Test
    fun registryFiltersTabletGlobalPerClient() {
        val server = WaylandServer("/tmp/unused", IdleWindowHooks)
        var blockedClient: Client? = null
        val allowedOut = ArrayList<Event>()
        val blockedOut = ArrayList<Event>()
        val allowed = Client(server, -1, allowedOut::add)
        val blocked = Client(server, -1, blockedOut::add).also { blockedClient = it }
        server.takesEveryEvent = { it !== blockedClient }

        fun advertised(
            client: Client,
            out: List<Event>,
        ): List<String> {
            val reg = client.register(RegistryResource(client, 2))
            reg.announce()
            return out.map(::decode).filter { it.objectId == 2 && it.opcode == 0 }.map { msg ->
                msg.payload.int
                Args(msg.payload, ArrayDeque()).apply { reset(4, msg.payload.limit()) }.string()!!
            }
        }

        assertTrue("zwp_tablet_manager_v2" in advertised(allowed, allowedOut))
        assertFalse("zwp_tablet_manager_v2" in advertised(blocked, blockedOut))
    }

    @Test
    fun hoverDownBarrelEraserAndLeaveEmitTabletV2Sequence() {
        val server = WaylandServer("/tmp/unused", IdleWindowHooks)
        val sent = ArrayList<Event>()
        val client = Client(server, -1, sent::add)
        val surface = client.register(Surface(client, 10, 4))
        val cursorSurface = client.register(Surface(client, 11, 4))
        val manager = client.register(TabletManagerResource(client, 30, 1))
        manager.request(0, argsOf(31, 5))

        assertTrue(server.input.tablet.wantsTablet(surface))
        assertEquals(0, sent.size)

        server.input.tablet.sample(
            surface = surface,
            eraser = false,
            down = false,
            x = 40.5f,
            y = 80.25f,
            pressure = 0f,
            distance = 0.5f,
            tiltX = 12f,
            tiltY = -6f,
            buttons = 0,
            timeMs = 1000,
        )

        val hoverMsgs = sent.map(::decode)
        val seatAdded = hoverMsgs.filter { it.objectId == 31 }
        assertEquals(listOf(0, 1), seatAdded.map { it.opcode })
        val tabletId = seatAdded[0].payload.getInt(0)
        val penId = seatAdded[1].payload.getInt(0)

        val penInitAndHover = hoverMsgs.filter { it.objectId == penId }
        assertEquals(listOf(0, 3, 3, 3, 4, 6, 10, 12, 13, 18), penInitAndHover.map { it.opcode })
        assertEquals(TABLET_TOOL_PEN, penInitAndHover[0].payload.getInt(0))
        assertEquals(listOf(1, 2, 3), penInitAndHover.subList(1, 4).map { it.payload.getInt(0) })
        assertEquals(tabletId, penInitAndHover[5].payload.getInt(4))
        assertEquals(surface.id, penInitAndHover[5].payload.getInt(8))

        val penTool = client.get<TabletToolResource>(penId)!!
        penTool.request(0, argsOf(1, cursorSurface.id, 4, 5))
        assertEquals(CursorShape.Hidden, server.input.cursor)

        sent.clear()
        server.input.tablet.sample(
            surface = surface,
            eraser = false,
            down = true,
            x = 42f,
            y = 84f,
            pressure = 0.75f,
            distance = 0f,
            tiltX = 10f,
            tiltY = -5f,
            buttons = STYLUS_BUTTON_PRIMARY,
            timeMs = 1016,
        )
        val downMsgs = sent.map(::decode).filter { it.objectId == penId }
        assertEquals(listOf(10, 8, 11, 13, 17, 18), downMsgs.map { it.opcode })
        assertEquals(BTN_STYLUS, downMsgs[4].payload.getInt(4))
        assertEquals(1, downMsgs[4].payload.getInt(8))

        sent.clear()
        server.input.tablet.sample(
            surface = surface,
            eraser = true,
            down = true,
            x = 50f,
            y = 90f,
            pressure = 1f,
            distance = 0f,
            tiltX = 0f,
            tiltY = 0f,
            buttons = 0,
            timeMs = 1032,
        )
        val switchMsgs = sent.map(::decode)
        val penLeave = switchMsgs.filter { it.objectId == penId }
        assertEquals(listOf(9, 17, 7, 18), penLeave.map { it.opcode })
        assertEquals(0, penLeave[1].payload.getInt(8))

        val eraserId = switchMsgs.single { it.objectId == 31 && it.opcode == 1 }.payload.getInt(0)
        val eraserMsgs = switchMsgs.filter { it.objectId == eraserId }
        assertEquals(TABLET_TOOL_ERASER, eraserMsgs[0].payload.getInt(0))
        assertTrue(eraserMsgs.any { it.opcode == 6 })
        assertTrue(eraserMsgs.any { it.opcode == 8 })
    }
}

private object IdleWindowHooks : WindowManagerHooks {
    override fun toplevelCreated(toplevel: XdgToplevel) = Unit

    override fun toplevelMapped(toplevel: XdgToplevel) = Unit

    override fun toplevelDestroyed(toplevel: XdgToplevel) = Unit

    override fun toplevelDrew(toplevel: XdgToplevel) = Unit

    override fun clientUnitsChanged(client: Client) = Unit

    override fun toplevelLimitsChanged(toplevel: XdgToplevel) = Unit
}
