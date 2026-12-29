package dev.omalauncher.wayland

internal const val OPAQUE_ALPHA = 255

class AlphaModifierResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_alpha_modifier_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                val taken = client.all(SurfaceAlphaResource::class.java).any { it.surface === surface }
                if (taken) return client.postError(id, ALREADY_CONSTRUCTED, "the surface already has an alpha modifier")
                client.register(SurfaceAlphaResource(client, newId, version, surface))
            }
        }
    }

    private companion object {
        const val ALREADY_CONSTRUCTED = 0
    }
}

class SurfaceAlphaResource(
    client: Client,
    id: Int,
    version: Int,
    val surface: Surface,
) : Resource(client, id, version) {
    override val iface = "wp_alpha_modifier_surface_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                if (surface.destroyed) return client.postError(id, NO_SURFACE, "the surface was destroyed")
                surface.setAlpha(fractionToByte(args.uint()))
            }
        }
    }

    override fun onDestroy() = surface.setAlpha(OPAQUE_ALPHA)

    private companion object {
        const val NO_SURFACE = 0
    }
}
