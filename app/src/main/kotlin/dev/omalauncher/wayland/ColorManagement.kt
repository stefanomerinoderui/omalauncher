package dev.omalauncher.wayland

private const val PERCEPTUAL = 0
private const val FEATURE_PARAMETRIC = 1
private const val FEATURE_MASTERING_DISPLAY = 5
private const val TRANSFER_GAMMA22 = 2
private const val TRANSFER_SRGB = 9
private const val TRANSFER_PQ = 11
private const val PRIMARIES_SRGB = 1
private const val PRIMARIES_BT2020 = 6
private const val LUMINANCE_STEPS = 10_000

private val TRANSFERS = listOf(TRANSFER_GAMMA22, TRANSFER_SRGB, TRANSFER_PQ)
private val PRIMARIES = listOf(PRIMARIES_SRGB, PRIMARIES_BT2020)
private val SRGB_CORNERS = listOf(640_000, 330_000, 300_000, 600_000, 150_000, 60_000, 312_700, 329_000)
private val BT2020_CORNERS = listOf(708_000, 292_000, 170_000, 797_000, 131_000, 46_000, 312_700, 329_000)

internal data class ImageDescription(
    val transfer: Int,
    val primaries: Int,
    val identity: Int,
    val peakNits: Int,
) {
    val hdr get() = transfer == TRANSFER_PQ
}

private fun plainPicture() = ImageDescription(TRANSFER_SRGB, PRIMARIES_SRGB, identity = 1, peakNits = 80)

private fun hdrPicture(peakNits: Int) = ImageDescription(TRANSFER_PQ, PRIMARIES_BT2020, identity = 2, peakNits)

private const val FIRST_CLIENT_IDENTITY = 3

private fun screenPicture(client: Client) = client.server.hdrPeakNits()?.let(::hdrPicture) ?: plainPicture()

private fun preferredPicture(surface: Surface) = if (surface.wsi != null) screenPicture(surface.client) else plainPicture()

internal fun tellPreferredPicture(surface: Surface) =
    surface.client.all(ColorFeedbackResource::class.java).filter { it.surface === surface }.forEach { it.preferredMayHaveChanged() }

class ColorManagerResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_color_manager_v1"

    init {
        send(event(0).uint(PERCEPTUAL))
        listOf(FEATURE_PARAMETRIC, FEATURE_MASTERING_DISPLAY).forEach { send(event(1).uint(it)) }
        TRANSFERS.forEach { send(event(2).uint(it)) }
        PRIMARIES.forEach { send(event(3).uint(it)) }
        send(event(4))
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> client.register(ColorOutputResource(client, args.newId(), version))
            2 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                val taken = client.all(ColorSurfaceResource::class.java).any { it.surface === surface }
                if (taken) return client.postError(id, SURFACE_EXISTS, "the surface already has colour management")
                client.register(ColorSurfaceResource(client, newId, version, surface))
            }
            3 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                client.register(ColorFeedbackResource(client, newId, version, surface))
            }
            5 -> client.register(ImageDescriptionCreator(client, args.newId(), version))
            else -> client.postError(id, UNSUPPORTED_FEATURE, "only pictures described by parameters are supported")
        }
    }

    private companion object {
        const val UNSUPPORTED_FEATURE = 0
        const val SURFACE_EXISTS = 1
    }
}

class ColorOutputResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_color_management_output_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> client.register(ImageDescriptionResource(client, args.newId(), version, screenPicture(client), tellsInformation = true))
        }
    }
}

class ColorSurfaceResource(
    client: Client,
    id: Int,
    version: Int,
    val surface: Surface,
) : Resource(client, id, version) {
    override val iface = "wp_color_management_surface_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) return destroy()
        if (surface.destroyed) return client.postError(id, INERT, "the surface is gone")
        when (opcode) {
            1 -> {
                val description = client.get<ImageDescriptionResource>(args.obj())?.description
                if (args.uint() != PERCEPTUAL) return client.postError(id, RENDER_INTENT, "only the perceptual intent is supported")
                if (description == null) return client.postError(id, IMAGE_DESCRIPTION, "the image description isn't ready")
                surface.setHdr(description.peakNits.takeIf { description.hdr })
            }
            2 -> surface.setHdr(null)
        }
    }

    override fun onDestroy() = surface.setHdr(null)

    private companion object {
        const val RENDER_INTENT = 0
        const val IMAGE_DESCRIPTION = 1
        const val INERT = 2
    }
}

class ColorFeedbackResource(
    client: Client,
    id: Int,
    version: Int,
    val surface: Surface,
) : Resource(client, id, version) {
    override val iface = "wp_color_management_surface_feedback_v1"

    private var told = preferredPicture(surface).identity

    fun preferredMayHaveChanged() {
        val identity = preferredPicture(surface).identity
        if (identity == told) return
        told = identity
        send(event(0).uint(identity))
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1, 2 -> {
                if (surface.destroyed) return client.postError(id, INERT, "the surface is gone")
                client.register(ImageDescriptionResource(client, args.newId(), version, preferredPicture(surface), tellsInformation = true))
            }
        }
    }

    private companion object {
        const val INERT = 0
    }
}

class ImageDescriptionCreator(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_image_description_creator_params_v1"

    private val set = HashSet<Int>()
    private var transfer = 0
    private var primaries = 0
    private var masteringPeak = 0
    private var maxContent = 0
    private var maxAverage = 0

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) return create(args.newId())
        if (opcode in UNSUPPORTED) return client.postError(id, UNSUPPORTED_FEATURE, "not one of the supported features")
        if (!set.add(opcode)) return client.postError(id, ALREADY_SET, "the parameter is already set")
        when (opcode) {
            SET_TRANSFER -> transfer = args.uint().also { if (it !in TRANSFERS) return client.postError(id, INVALID_TRANSFER, "unsupported transfer function $it") }
            SET_PRIMARIES -> primaries = args.uint().also { if (it !in PRIMARIES) return client.postError(id, INVALID_PRIMARIES, "unsupported primaries $it") }
            SET_MASTERING_LUMINANCE -> {
                val darkest = Integer.toUnsignedLong(args.uint()) / LUMINANCE_STEPS.toDouble()
                val brightest = Integer.toUnsignedLong(args.uint()).toDouble()
                if (brightest <= darkest) return client.postError(id, INVALID_LUMINANCE, "the brightest isn't above the darkest")
                masteringPeak = brightest.toInt()
            }
            SET_MAX_CONTENT -> maxContent = args.uint()
            SET_MAX_AVERAGE -> maxAverage = args.uint()
        }
    }

    private fun create(newId: Int) {
        if (SET_TRANSFER !in set || SET_PRIMARIES !in set) return client.postError(id, INCOMPLETE_SET, "transfer function and primaries are needed")
        if (maxContent in 0..<maxAverage && SET_MAX_CONTENT in set) return client.postError(id, INVALID_LUMINANCE, "the average is brighter than the brightest")
        val possible = (transfer == TRANSFER_PQ) == (primaries == PRIMARIES_BT2020)
        val description = ImageDescription(transfer, primaries, client.server.nextImageIdentity(FIRST_CLIENT_IDENTITY), peakNits = if (maxContent > 0) maxContent else masteringPeak).takeIf { possible }
        destroy()
        client.register(ImageDescriptionResource(client, newId, version, description, tellsInformation = false))
    }

    private companion object {
        const val SET_TRANSFER = 1
        const val SET_PRIMARIES = 3
        const val SET_MASTERING_LUMINANCE = 7
        const val SET_MAX_CONTENT = 8
        const val SET_MAX_AVERAGE = 9
        val UNSUPPORTED = listOf(2, 4, 5)
        const val INCOMPLETE_SET = 0
        const val ALREADY_SET = 1
        const val UNSUPPORTED_FEATURE = 2
        const val INVALID_TRANSFER = 3
        const val INVALID_PRIMARIES = 4
        const val INVALID_LUMINANCE = 5
    }
}

class ImageDescriptionResource internal constructor(
    client: Client,
    id: Int,
    version: Int,
    internal val description: ImageDescription?,
    private val tellsInformation: Boolean,
) : Resource(client, id, version) {
    override val iface = "wp_image_description_v1"

    init {
        if (description == null) {
            send(event(0).uint(CAUSE_UNSUPPORTED).string("unsupported combination of transfer function and primaries"))
        } else {
            send(event(1).uint(description.identity))
        }
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val known = description ?: return client.postError(id, NOT_READY, "the image description isn't ready")
                if (!tellsInformation) return client.postError(id, NO_INFORMATION, "the program made this image description itself")
                client.register(ImageInformationResource(client, args.newId(), version)).tell(known)
            }
        }
    }

    private companion object {
        const val NOT_READY = 0
        const val NO_INFORMATION = 1
        const val CAUSE_UNSUPPORTED = 1
    }
}

class ImageInformationResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_image_description_info_v1"

    internal fun tell(picture: ImageDescription) {
        val corners = if (picture.primaries == PRIMARIES_BT2020) BT2020_CORNERS else SRGB_CORNERS
        send(corners.fold(event(2), Event::int))
        send(event(3).uint(picture.primaries))
        send(event(5).uint(picture.transfer))
        if (picture.hdr) send(event(6).uint(0).uint(LUMINANCE_STEPS).uint(HDR_REFERENCE_NITS)) else send(event(6).uint(2_000).uint(80).uint(80))
        send(corners.fold(event(7), Event::int))
        send(event(8).uint(if (picture.hdr) 0 else 2_000).uint(picture.peakNits))
        send(event(0))
        destroy()
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) = Unit

    private companion object {
        const val HDR_REFERENCE_NITS = 203
    }
}
