package dev.omalauncher.wayland

import kotlin.math.abs

internal const val CONTENT_NONE = 0
internal const val CONTENT_VIDEO = 2

class ContentTypeManagerResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_content_type_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                val taken = client.all(SurfaceContentTypeResource::class.java).any { it.surface === surface }
                if (taken) return client.postError(id, ALREADY_CONSTRUCTED, "the surface already has a content type")
                client.register(SurfaceContentTypeResource(client, newId, version, surface))
            }
        }
    }

    private companion object {
        const val ALREADY_CONSTRUCTED = 0
    }
}

class SurfaceContentTypeResource(
    client: Client,
    id: Int,
    version: Int,
    val surface: Surface,
) : Resource(client, id, version) {
    override val iface = "wp_content_type_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> surface.setContentType(args.uint())
        }
    }

    override fun onDestroy() = surface.setContentType(CONTENT_NONE)
}

internal class VideoRate {
    private var start = 0L
    private var last = 0L
    private var pictures = 0
    private var measured = 0

    @Volatile
    var rate = 0
        private set

    fun picture(now: Long) {
        if (pictures == 0 || now - last > LONGEST_GAP_NANOS) {
            start = now
            pictures = 0
        }
        pictures++
        last = now
        val elapsed = now - start
        if (elapsed < WINDOW_NANOS) return
        val next = commonVideoRate((pictures - 1) * 1e9 / elapsed)
        if (next == measured) rate = next
        measured = next
        start = now
        pictures = 1
    }

    fun reset() {
        pictures = 0
        measured = 0
        rate = 0
    }

    private companion object {
        const val WINDOW_NANOS = 1_000_000_000L
        const val LONGEST_GAP_NANOS = 500_000_000L
    }
}

private val COMMON_VIDEO_RATES = listOf(24, 25, 30, 50, 60)
private const val RATE_TOLERANCE = 0.02

internal fun commonVideoRate(measured: Double): Int {
    val nearest = COMMON_VIDEO_RATES.minBy { abs(it - measured) }
    return if (abs(nearest - measured) <= nearest * RATE_TOLERANCE) nearest else 0
}

private const val FILLING_PERCENT = 90

internal fun windowVideoRate(
    layers: List<Layer>,
    width: Int,
    height: Int,
): Int =
    layers
        .lastOrNull {
            it.surface.contentType == CONTENT_VIDEO &&
                (it.width * 100 >= width * FILLING_PERCENT || it.height * 100 >= height * FILLING_PERCENT)
        }?.surface
        ?.videoRate
        ?.rate ?: 0
