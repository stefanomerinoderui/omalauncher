package dev.omalauncher.linux.portal

import android.util.Log
import dev.omalauncher.dbus.DBusConnection
import dev.omalauncher.dbus.DBusMessage
import dev.omalauncher.dbus.Variant
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch
import java.net.URI

private const val TAG = "portal"

class DesktopPortal(
    private val host: PortalHost,
    private val scope: CoroutineScope,
) {
    private class Request(
        val owner: String,
        val onClose: () -> Unit,
    )

    private data class NotificationKey(
        val owner: String,
        val id: String,
    )

    private lateinit var bus: DBusConnection
    private val requests = HashMap<String, Request>()
    private val awake = HashSet<String>()
    private val notifications = HashMap<NotificationKey, Int>()
    private var appearance = host.appearance()

    fun serve(bus: DBusConnection): Boolean {
        this.bus = bus
        bus.callBus("AddMatch", "s", "type='signal',sender='${DBusConnection.BUS}',member='NameOwnerChanged'")
        return bus.callBus("RequestName", "su", NAME, DO_NOT_QUEUE) == listOf(PRIMARY_OWNER)
    }

    fun receive(message: DBusMessage) {
        if (message.type == DBusMessage.Type.SIGNAL) return ownerChanged(message)
        try {
            answer(message)
        } catch (e: ClassCastException) {
            bus.refuse(message, INVALID_ARGS, "wrong arguments for ${message.member}: ${message.signature}")
        } catch (e: IndexOutOfBoundsException) {
            bus.refuse(message, INVALID_ARGS, "missing arguments for ${message.member}")
        }
    }

    @Synchronized
    fun appearanceChanged() {
        val now = host.appearance()
        if (now == appearance) return
        val before = appearance.settings()
        appearance = now
        now.settings().filter { (key, value) -> before[key] != value }.forEach { (key, value) ->
            signal(SETTINGS, "SettingChanged", "ssv", APPEARANCE, key, value)
        }
    }

    @Synchronized
    fun closed() {
        requests.values.toList().forEach { it.onClose() }
        requests.clear()
        notifications.clear()
    }

    private fun answer(message: DBusMessage) {
        when (message.iface) {
            "org.freedesktop.DBus.Peer" -> if (message.member == "Ping") bus.reply(message) else unknown(message)
            "org.freedesktop.DBus.Properties" -> property(message)
            "org.freedesktop.DBus.Introspectable" -> bus.reply(message, "s", introspection(message.path.orEmpty()))
            REQUEST -> if (message.member == "Close") close(message) else unknown(message)
            SETTINGS -> settings(message)
            OPEN_URI -> open(message)
            NOTIFICATION -> notification(message)
            INHIBIT -> if (message.member == "Inhibit") inhibit(message) else unknown(message)
            FILE_CHOOSER -> choose(message)
            else -> unknown(message)
        }
    }

    private fun unknown(message: DBusMessage) = bus.refuse(message, "org.freedesktop.DBus.Error.UnknownMethod", "no ${message.iface}.${message.member} here")

    private fun property(message: DBusMessage) {
        val version = VERSIONS[message.body[0] as String]?.let { Variant("u", it) }
        when {
            message.member == "GetAll" -> bus.reply(message, "a{sv}", version?.let { mapOf("version" to it) }.orEmpty())
            message.member == "Get" && message.body[1] == "version" && version != null -> bus.reply(message, "v", version)
            else -> bus.refuse(message, "org.freedesktop.DBus.Error.UnknownProperty", "no such property")
        }
    }

    private fun introspection(path: String): String {
        if (path != PATH) return "<node/>"
        return VERSIONS.keys.joinToString("", "<node>", "</node>") { "<interface name=\"$it\"><property name=\"version\" type=\"u\" access=\"read\"/></interface>" }
    }

    private fun settings(message: DBusMessage) {
        val all = host.appearance().settings()
        if (message.member == "ReadAll") {
            val found = if (asksForAppearance(strings(message.body[0]))) mapOf(APPEARANCE to all) else emptyMap()
            return bus.reply(message, "a{sa{sv}}", found)
        }
        val value = if (message.body[0] == APPEARANCE) all[message.body[1]] else null
        when {
            value == null -> bus.refuse(message, "org.freedesktop.portal.Error.NotFound", "no such setting")
            message.member == "ReadOne" -> bus.reply(message, "v", value)
            message.member == "Read" -> bus.reply(message, "v", Variant("v", value))
            else -> unknown(message)
        }
    }

    private fun open(message: DBusMessage) {
        val handle = begin(message, options(message, 2)) ?: return
        val opened =
            when (message.member) {
                "OpenURI" -> openUri(message.body[1] as String)
                "OpenFile" -> message.files.firstOrNull()?.let(host::openFile)
                "OpenDirectory" -> message.files.firstOrNull()?.let { file -> (if (file.isDirectory) file else file.parentFile)?.let(host::openFolder) }
                else -> null
            }
        respond(message, handle, if (opened == true) SUCCESS else FAILED)
    }

    private fun openUri(uri: String): Boolean {
        val scheme = runCatching { URI(uri).scheme }.getOrNull() ?: uri.substringBefore(':')
        return scheme.lowercase() in OPENED_SCHEMES && host.openUrl(uri)
    }

    private fun notification(message: DBusMessage) {
        val key = NotificationKey(message.sender.orEmpty(), message.body[0] as String)
        when (message.member) {
            "AddNotification" -> {
                val content = options(message, 1)
                val title = content.text("title") ?: return bus.refuse(message, INVALID_ARGS, "a notification needs a title")
                host.notify(notifications[key], title, content.text("body"))?.let { notifications[key] = it }
            }
            "RemoveNotification" -> notifications.remove(key)?.let(host::cancelNotification)
            else -> return unknown(message)
        }
        bus.reply(message)
    }

    private fun inhibit(message: DBusMessage) {
        val flags = message.body[1] as UInt
        val owner = message.sender.orEmpty()
        val handle = handle(owner, options(message, 2))
        if (flags and (SUSPEND or IDLE) != 0u) keepAwake(handle, owner)
        bus.reply(message, "o", handle)
        respond(message, handle, SUCCESS)
    }

    @Synchronized
    private fun keepAwake(
        handle: String,
        owner: String,
    ) {
        awake += handle
        requests[handle] =
            Request(owner) {
                awake -= handle
                host.keepScreenOn(awake.isNotEmpty())
            }
        host.keepScreenOn(true)
    }

    private fun choose(message: DBusMessage) {
        val title = message.body[1] as String
        val options = options(message, 2)
        val folder = (options["current_folder"]?.value as? ByteArray)?.pathText()
        val request =
            when (message.member) {
                "OpenFile" -> PickRequest(title, if (options["directory"]?.value == true) PickRequest.Kind.FOLDER else PickRequest.Kind.FILES, options["multiple"]?.value == true, folder)
                "SaveFile" -> saveRequest(title, options, folder)
                else -> return unknown(message)
            }
        val handle = begin(message, options) ?: return
        val picking =
            scope.launch(start = CoroutineStart.LAZY) {
                val picked = host.pick(request)
                forget(handle)
                respond(message, handle, if (picked.isEmpty()) CANCELLED else SUCCESS, mapOf("uris" to Variant("as", picked.map(::fileUri))))
            }
        keep(handle, Request(message.sender.orEmpty()) { picking.cancel() })
        picking.start()
    }

    private fun saveRequest(
        title: String,
        options: Map<String, Variant>,
        folder: String?,
    ): PickRequest {
        val current = (options["current_file"]?.value as? ByteArray)?.pathText()
        val name = options.text("current_name") ?: current?.substringAfterLast('/').orEmpty()
        return PickRequest(title, PickRequest.Kind.SAVE, folder = folder ?: current?.substringBeforeLast('/')?.ifEmpty { "/" }, name = name)
    }

    @Synchronized
    private fun keep(
        handle: String,
        request: Request,
    ) {
        requests[handle] = request
    }

    @Synchronized
    private fun forget(handle: String) {
        requests.remove(handle)
    }

    private fun begin(
        message: DBusMessage,
        options: Map<String, Variant>,
    ): String? {
        if (message.iface == OPEN_URI && message.member !in OPEN_METHODS) return null.also { unknown(message) }
        return handle(message.sender.orEmpty(), options).also { bus.reply(message, "o", it) }
    }

    private fun handle(
        sender: String,
        options: Map<String, Variant>,
    ): String {
        val token = options.text("handle_token")?.takeIf(TOKEN::matches) ?: "omalauncher${System.nanoTime()}"
        return "$PATH/request/${sender.removePrefix(":").replace('.', '_')}/$token"
    }

    private fun respond(
        message: DBusMessage,
        handle: String,
        response: UInt,
        results: Map<String, Variant> = emptyMap(),
    ) = bus.send(DBusMessage(DBusMessage.Type.SIGNAL, handle, REQUEST, "Response", destination = message.sender, signature = "ua{sv}", body = listOf(response, results)))

    private fun signal(
        iface: String,
        member: String,
        signature: String,
        vararg body: Any,
    ) = bus.send(DBusMessage(DBusMessage.Type.SIGNAL, PATH, iface, member, signature = signature, body = body.toList()))

    @Synchronized
    private fun close(message: DBusMessage) {
        requests.remove(message.path)?.onClose?.invoke()
        bus.reply(message)
    }

    @Synchronized
    private fun ownerChanged(message: DBusMessage) {
        if (message.member != "NameOwnerChanged" || message.body.getOrNull(2) != "") return
        val gone = message.body[0]
        val ended = requests.filterValues { it.owner == gone }
        requests -= ended.keys
        ended.values.forEach { it.onClose() }
        notifications.keys.removeAll { it.owner == gone }
        if (ended.isNotEmpty()) Log.i(TAG, "$gone left with ${ended.size} requests open")
    }

    companion object {
        const val NAME = "org.freedesktop.portal.Desktop"
        internal const val PATH = "/org/freedesktop/portal/desktop"
        private const val DO_NOT_QUEUE = 4u
        private const val PRIMARY_OWNER = 1u

        private const val REQUEST = "org.freedesktop.portal.Request"
        private const val SETTINGS = "org.freedesktop.portal.Settings"
        private const val OPEN_URI = "org.freedesktop.portal.OpenURI"
        private const val NOTIFICATION = "org.freedesktop.portal.Notification"
        private const val INHIBIT = "org.freedesktop.portal.Inhibit"
        private const val FILE_CHOOSER = "org.freedesktop.portal.FileChooser"
        private val VERSIONS = mapOf(SETTINGS to 2u, OPEN_URI to 3u, NOTIFICATION to 1u, INHIBIT to 1u, FILE_CHOOSER to 3u)

        private const val INVALID_ARGS = "org.freedesktop.DBus.Error.InvalidArgs"
        private const val SUCCESS = 0u
        private const val CANCELLED = 1u
        private const val FAILED = 2u
        private const val SUSPEND = 4u
        private const val IDLE = 8u
        private val OPEN_METHODS = setOf("OpenURI", "OpenFile", "OpenDirectory")
        private val OPENED_SCHEMES = setOf("http", "https", "mailto", "tel", "geo")
        private val TOKEN = Regex("[A-Za-z0-9_]+")

        internal fun fileUri(path: String) = "file://" + path.toByteArray().joinToString("") { byte -> byte.toInt().toChar().takeIf { it in URI_SAFE }?.toString() ?: "%%%02X".format(byte.toInt() and 0xff) }

        private val URI_SAFE = (('a'..'z') + ('A'..'Z') + ('0'..'9')).toSet() + "-._~/".toSet()

        private fun ByteArray.pathText() = String(this).substringBefore('\u0000').ifEmpty { null }

        private fun strings(value: Any) = (value as List<*>).map { it as String }

        private fun options(
            message: DBusMessage,
            at: Int,
        ): Map<String, Variant> = (message.body[at] as Map<*, *>).entries.associate { (key, value) -> key as String to value as Variant }

        private fun Map<String, Variant>.text(key: String) = get(key)?.value as? String
    }
}
