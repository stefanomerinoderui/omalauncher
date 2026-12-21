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
            1 -> setSource(args.int(), args.int(), args.int(), args.int())
            2 -> surface.setDestination(args.int(), args.int())
        }
    }

    override fun onDestroy() {
        surface.setDestination(-1, -1)
        surface.setSource(null)
    }

    private fun setSource(
        x: Int,
        y: Int,
        width: Int,
        height: Int,
    ) {
        when {
            x == UNSET && y == UNSET && width == UNSET && height == UNSET -> surface.setSource(null)
            x < 0 || y < 0 || width <= 0 || height <= 0 -> client.postError(id, BAD_VALUE, "invalid source rectangle")
            else -> surface.setSource(SourceRect(x / FIXED_ONE, y / FIXED_ONE, width / FIXED_ONE, height / FIXED_ONE))
        }
    }

    private companion object {
        const val FIXED_ONE = 256f
        const val UNSET = -256
        const val BAD_VALUE = 0
    }
}
