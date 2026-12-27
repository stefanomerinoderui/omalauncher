package dev.omalauncher.wayland

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayBoundsTest {
    private val server = WaylandServer("/tmp/unused", NoopWindowHooks)
    private val client = Client(server, -1) { }
    private val surface = Surface(client, 10, 4)

    @Test
    fun emptyOrStorelessLayersProduceNoOverlay() {
        val out = IntArray(4)
        assertFalse(overlayBounds(emptyList(), 1080, 1920, out))
        assertFalse(overlayBounds(listOf(Layer(surface, null, 10, 20, 100, 100, 1f, inPopup = true)), 1080, 1920, out))
        val store = PixelStore(50, 50, opaque = false)
        assertFalse(overlayBounds(listOf(Layer(surface, store, 10, 20, 0, 50, 1f, inPopup = true)), 1080, 1920, out))
        assertFalse(overlayBounds(listOf(Layer(surface, store, 1200, 20, 50, 50, 1f, inPopup = true)), 1080, 1920, out))
    }

    @Test
    fun multiplePopupLayersClampToWindowBounds() {
        val store = PixelStore(100, 100, opaque = false)
        val out = IntArray(4)
        val layers =
            listOf(
                Layer(surface, store, -20, 40, 120, 80, 1f, inPopup = true),
                Layer(surface, store, 300, 500, 900, 200, 1f, inPopup = true),
            )
        assertTrue(overlayBounds(layers, 1080, 1920, out))
        assertArrayEquals(intArrayOf(0, 40, 1080, 700), out)
    }
}

internal object NoopWindowHooks : WindowManagerHooks {
    override fun toplevelCreated(toplevel: XdgToplevel) = Unit

    override fun toplevelMapped(toplevel: XdgToplevel) = Unit

    override fun toplevelDestroyed(toplevel: XdgToplevel) = Unit

    override fun toplevelDrew(toplevel: XdgToplevel) = Unit

    override fun clientUnitsChanged(client: Client) = Unit

    override fun toplevelLimitsChanged(toplevel: XdgToplevel) = Unit
}
