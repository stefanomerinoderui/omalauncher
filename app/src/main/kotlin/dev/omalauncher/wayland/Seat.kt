package dev.omalauncher.wayland

class OutputResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wl_output"

    private var named = false

    init {
        sendState()
    }

    fun sendState() {
        val o = client.server.output
        send(
            event(0)
                .int(0)
                .int(0)
                .int(o.physicalWidthMm)
                .int(o.physicalHeightMm)
                .int(0)
                .string("Android")
                .string("Display")
                .int(0),
        )
        if (client.aspectModes) {
            for ((w, h) in sameAspectModes(o.widthPx, o.heightPx)) send(event(1).uint(0).int(w).int(h).int(o.refreshMilliHertz))
        }
        send(event(1).uint(3).int(o.widthPx).int(o.heightPx).int(o.refreshMilliHertz)) // current | preferred
        if (version >= 2) send(event(3).int(if (client.pixelUnits) 1 else o.scale))
        if (version >= 4) {
            if (!named) send(event(4).string("Android-1"))
            named = true
            send(event(5).string("Android display"))
        }
        if (version >= 2) send(event(2))
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }
}

class SeatResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wl_seat"

    init {
        send(event(0).uint(1 or 2 or 4)) // pointer | keyboard | touch
        if (version >= 2) send(event(1).string("seat0"))
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> client.register(PointerResource(client, args.newId(), version))
            1 -> client.server.input.addKeyboard(client.register(KeyboardResource(client, args.newId(), version)))
            2 -> client.register(TouchResource(client, args.newId(), version))
            3 -> destroy()
        }
    }
}

class PointerResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wl_pointer"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> {
                args.uint()
                client.setCursor(client.get<Surface>(args.obj()), args.int(), args.int())
            }
            1 -> destroy()
        }
    }

    fun frame() {
        if (version >= 5) send(event(5))
    }
}

class TouchResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wl_touch"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }
}

class KeyboardResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wl_keyboard"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }

    override fun onDestroy() = client.server.input.removeKeyboard(this)
}

internal fun sameAspectModes(
    width: Int,
    height: Int,
): List<Pair<Int, Int>> =
    listOf(1, 2, 3, 4).flatMap { n -> listOf(n to (n + 1), 1 to (n + 1)) }.distinct().map { (num, den) ->
        val w = width * num / den
        w to (w.toLong() * height / width).toInt()
    }.filter { (w, h) -> w >= MIN_MODE_WIDTH && h >= MIN_MODE_HEIGHT && w < width }.distinct()

private const val MIN_MODE_WIDTH = 640
private const val MIN_MODE_HEIGHT = 288
