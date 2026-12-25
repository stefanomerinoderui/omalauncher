package dev.omalauncher.linux.portal

import dev.omalauncher.dbus.DBusCallException
import dev.omalauncher.dbus.DBusConnection
import dev.omalauncher.dbus.DBusMessage
import dev.omalauncher.dbus.TestBus
import dev.omalauncher.dbus.Variant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

class DesktopPortalTest {
    @get:Rule val bus = TestBus()

    @get:Rule val dir = TemporaryFolder()

    private class Host : PortalHost {
        @Volatile var look = Appearance(dark = true, accent = Triple(0.5, 0.25, 1.0))
        val awake = LinkedBlockingQueue<Boolean>()
        val opened = LinkedBlockingQueue<String>()
        val notified = LinkedBlockingQueue<Triple<Int?, String, String?>>()
        val cancelled = LinkedBlockingQueue<Int>()
        val asked = LinkedBlockingQueue<PickRequest>()
        val pickingEnded = CompletableDeferred<Unit>()

        @Volatile var picked: List<String>? = emptyList()

        override fun appearance() = look

        override fun openUrl(url: String) = opened.add(url)

        override fun openFile(file: File) = false

        override fun openFolder(folder: File) = false

        override fun notify(
            replacing: Int?,
            title: String,
            text: String?,
        ): Int {
            notified += Triple(replacing, title, text)
            return replacing ?: 7
        }

        override fun cancelNotification(id: Int) {
            cancelled += id
        }

        override fun keepScreenOn(on: Boolean) {
            awake += on
        }

        override suspend fun pick(request: PickRequest): List<String> {
            asked += request
            try {
                return picked ?: awaitCancellation()
            } finally {
                pickingEnded.complete(Unit)
            }
        }
    }

    private val host = Host()
    private lateinit var portal: DesktopPortal
    private lateinit var client: DBusConnection
    private val signals = LinkedBlockingQueue<DBusMessage>()

    @Before
    fun setUp() {
        portal = DesktopPortal(host, CoroutineScope(Dispatchers.Default))
        assertTrue(portal.serve(bus.connect(portal::receive)))
        client = bus.connect { if (it.member != "NameAcquired") signals += it }
        client.callBus("AddMatch", "s", "type='signal',path='${DesktopPortal.PATH}'")
    }

    private fun call(
        iface: String,
        member: String,
        signature: String = "",
        vararg body: Any,
        path: String = DesktopPortal.PATH,
    ) = client.call(DBusMessage(DBusMessage.Type.CALL, path, "org.freedesktop.portal.$iface", member, destination = DesktopPortal.NAME, signature = signature, body = body.toList()))

    private fun <T> LinkedBlockingQueue<T>.next(): T? = poll(5, TimeUnit.SECONDS)

    private fun token(name: String) = mapOf("handle_token" to Variant("s", name))

    private fun response() = signals.next()!!.also { assertEquals("Response", it.member) }

    @Test
    fun programsReadTheThemeAndHearOfAChange() {
        val dark = Variant("u", 1u)
        assertEquals(listOf(dark), call("Settings", "ReadOne", "ss", "org.freedesktop.appearance", "color-scheme"))
        assertEquals(listOf(Variant("v", dark)), call("Settings", "Read", "ss", "org.freedesktop.appearance", "color-scheme"))
        val all = call("Settings", "ReadAll", "as", listOf("org.freedesktop.*")).single() as Map<*, *>
        assertEquals(setOf("color-scheme", "accent-color"), (all["org.freedesktop.appearance"] as Map<*, *>).keys)
        assertEquals(emptyMap<Any, Any>(), call("Settings", "ReadAll", "as", listOf("org.gnome.desktop.interface")).single())
        assertThrows(DBusCallException::class.java) { call("Settings", "ReadOne", "ss", "org.gnome.desktop.interface", "gtk-theme") }

        portal.appearanceChanged()
        host.look = host.look.copy(dark = false)
        portal.appearanceChanged()
        assertEquals(listOf("org.freedesktop.appearance", "color-scheme", Variant("u", 2u)), signals.next()!!.body)
        assertTrue(signals.isEmpty())
    }

    @Test
    fun aLinkOpensAndTheHandleIsTheOneTheProgramExpects() {
        val name = client.callBus("GetNameOwner", "s", DesktopPortal.NAME)
        assertEquals(1, name.size)
        val handle = call("OpenURI", "OpenURI", "ssa{sv}", "", "https://example.org/a", token("t1")).single() as String
        assertTrue(handle, handle.startsWith(DesktopPortal.PATH + "/request/1_") && handle.endsWith("/t1"))
        assertEquals("https://example.org/a", host.opened.next())
        response().let {
            assertEquals(handle, it.path)
            assertEquals(0u, it.body[0])
        }
        call("OpenURI", "OpenURI", "ssa{sv}", "", "intent://x#Intent;end", emptyMap<String, Variant>())
        assertEquals(2u, response().body[0])
        assertTrue(host.opened.isEmpty())
    }

    @Test
    fun notificationsAreReplacedAndRemoved() {
        fun add(title: String) = call("Notification", "AddNotification", "sa{sv}", "n1", mapOf("title" to Variant("s", title), "body" to Variant("s", "text")))
        add("one")
        add("two")
        assertEquals(Triple(null, "one", "text"), host.notified.next())
        assertEquals(Triple(7, "two", "text"), host.notified.next())
        call("Notification", "RemoveNotification", "s", "n1")
        assertEquals(7, host.cancelled.next())
        assertThrows(DBusCallException::class.java) { call("Notification", "AddNotification", "sa{sv}", "n2", emptyMap<String, Variant>()) }
    }

    @Test
    fun theScreenStaysOnUntilTheProgramClosesOrLeaves() {
        val handle = call("Inhibit", "Inhibit", "sua{sv}", "", 8u, token("i1")).single() as String
        assertEquals(true, host.awake.next())
        call("Request", "Close", path = handle)
        assertEquals(false, host.awake.next())
        call("Inhibit", "Inhibit", "sua{sv}", "", 1u, token("logout"))
        assertTrue(host.awake.isEmpty())
        call("Inhibit", "Inhibit", "sua{sv}", "", 4u, token("i2"))
        assertEquals(true, host.awake.next())
        client.close()
        assertEquals(false, host.awake.next())
    }

    @Test
    fun aFileIsPicked() {
        host.picked = listOf("/root/a b/ñ.txt")
        val options = token("f") + mapOf("multiple" to Variant("b", true), "current_folder" to Variant("ay", "/root/a b\u0000".toByteArray()))
        call("FileChooser", "OpenFile", "ssa{sv}", "", "Open it", options)
        assertEquals(PickRequest("Open it", PickRequest.Kind.FILES, multiple = true, folder = "/root/a b"), host.asked.next())
        val body = response().body
        assertEquals(0u, body[0])
        assertEquals(mapOf("uris" to Variant("as", listOf("file:///root/a%20b/%C3%B1.txt"))), body[1])
    }

    @Test
    fun savingSuggestsTheNameAndGivingUpIsCancelled() {
        call("FileChooser", "SaveFile", "ssa{sv}", "", "Save", mapOf("current_file" to Variant("ay", "/root/x/old.txt\u0000".toByteArray())))
        assertEquals(PickRequest("Save", PickRequest.Kind.SAVE, folder = "/root/x", name = "old.txt"), host.asked.next())
        assertEquals(1u, response().body[0])
    }

    @Test
    fun aProgramThatLeavesClosesItsPicker() {
        host.picked = null
        call("FileChooser", "OpenFile", "ssa{sv}", "", "Open", emptyMap<String, Variant>())
        assertTrue(host.asked.next() != null)
        client.close()
        val end = System.nanoTime() + 5_000_000_000
        while (!host.pickingEnded.isCompleted && System.nanoTime() < end) Thread.sleep(10)
        assertTrue(host.pickingEnded.isCompleted)
    }

    @Test
    fun wrongArgumentsAndUnknownMethodsAreErrors() {
        assertEquals("org.freedesktop.DBus.Error.InvalidArgs", assertThrows(DBusCallException::class.java) { call("OpenURI", "OpenURI", "s", "x") }.error)
        assertEquals("org.freedesktop.DBus.Error.InvalidArgs", assertThrows(DBusCallException::class.java) { call("Settings", "ReadAll", "s", "x") }.error)
        assertEquals("org.freedesktop.DBus.Error.UnknownMethod", assertThrows(DBusCallException::class.java) { call("Camera", "AccessCamera", "a{sv}", emptyMap<String, Variant>()) }.error)
        assertEquals("org.freedesktop.DBus.Error.UnknownMethod", assertThrows(DBusCallException::class.java) { call("OpenURI", "Other", "ssa{sv}", "", "", emptyMap<String, Variant>()) }.error)
    }

    @Test
    fun aSecondPortalStepsBack() {
        val other = DesktopPortal(Host(), CoroutineScope(Dispatchers.Default))
        assertFalse(other.serve(bus.connect(other::receive)))
    }

    @Test
    fun aPortalTheUserInstalledIsLeftAlone() {
        assertFalse(SessionPortal.hasOwnPortal(dir.root))
        File(dir.root, "usr/share/xdg-desktop-portal/portals").mkdirs()
        assertFalse(SessionPortal.hasOwnPortal(dir.root))
        File(dir.root, "usr/share/xdg-desktop-portal/portals/gtk.portal").writeText("")
        assertTrue(SessionPortal.hasOwnPortal(dir.root))
    }
}
