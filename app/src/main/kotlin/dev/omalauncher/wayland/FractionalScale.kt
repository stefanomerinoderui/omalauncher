package dev.omalauncher.wayland

import kotlin.math.floor

private const val SCALE_ONE = 120

internal fun fractionalScale(scale: Float): Int = floor(scale * SCALE_ONE + ROUNDING_SLACK).toInt().coerceAtLeast(1)

internal fun scaleOf(fraction: Int): Float = fraction / SCALE_ONE.toFloat()

private const val ROUNDING_SLACK = 0.001f

class FractionalScaleManagerResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_fractional_scale_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                val taken = client.all(FractionalScaleResource::class.java).any { it.surface === surface }
                if (taken) return client.postError(id, FRACTIONAL_SCALE_EXISTS, "the surface already has a fractional scale")
                client.scaleFractionally()
                val scale = client.server.toplevelOf(surface)?.preferredScale ?: fractionalScale(client.server.output.scale.toFloat())
                client.register(FractionalScaleResource(client, newId, version, surface)).prefer(scale)
            }
        }
    }

    private companion object {
        const val FRACTIONAL_SCALE_EXISTS = 0
    }
}

class FractionalScaleResource(
    client: Client,
    id: Int,
    version: Int,
    val surface: Surface,
) : Resource(client, id, version) {
    override val iface = "wp_fractional_scale_v1"

    private var preferred = 0

    fun prefer(scale: Int) {
        if (scale == preferred) return
        preferred = scale
        send(event(0).uint(scale))
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) destroy()
    }
}
