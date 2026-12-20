package dev.omalauncher.wayland

class ViewporterResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_viewporter"

    init {
        client.offerAspectModes()
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                client.usePixelUnits()
                client.register(ViewportResource(client, newId, version, surface))
            }
        }
    }
}

class ViewportResource(
    client: Client,
    id: Int,
    version: Int,
    private val surface: Surface,
) : Resource(client, id, version) {
    override val iface = "wp_viewport"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                args.int()
                args.int()
                surface.setSource(args.int() / FIXED_ONE, args.int() / FIXED_ONE)
            }
            2 -> surface.setDestination(args.int(), args.int())
        }
    }

    override fun onDestroy() {
        surface.setDestination(-1, -1)
        surface.setSource(-1f, -1f)
    }

    private companion object {
        const val FIXED_ONE = 256f
    }
}
