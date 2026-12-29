package dev.omalauncher.wayland

class SinglePixelBufferManagerResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wp_single_pixel_buffer_manager_v1"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> client.register(SinglePixelBuffer(client, args.newId(), premultipliedAbgr(args.uint(), args.uint(), args.uint(), args.uint())))
        }
    }
}

class SinglePixelBuffer(
    client: Client,
    id: Int,
    private val abgr: Int,
) : BufferResource(client, id) {
    override val width get() = 1
    override val height get() = 1
    override val opaque get() = false

    override fun copyTo(
        store: PixelStore,
        flat: IntArray,
        count: Int,
    ): Boolean {
        Native.storeFill(store.ptr, abgr)
        return true
    }
}

internal fun premultipliedAbgr(
    r: Int,
    g: Int,
    b: Int,
    a: Int,
): Int {
    val alpha = fractionToByte(a)
    fun channel(value: Int) = fractionToByte(value).coerceAtMost(alpha)
    return (alpha shl 24) or (channel(b) shl 16) or (channel(g) shl 8) or channel(r)
}

internal fun fractionToByte(ofUintMax: Int): Int {
    val max = 0xffffffffL
    return ((ofUintMax.toUInt().toLong() * 255 + max / 2) / max).toInt()
}
