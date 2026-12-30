package dev.omalauncher.wayland

import java.util.concurrent.atomic.AtomicInteger

private const val COPY_CHECK_NANOS = 1_000_000L

class CompositorResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wl_compositor"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> client.register(Surface(client, args.newId(), version))
            1 -> client.register(Region(client, args.newId(), version))
        }
    }
}

class Region(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wl_region"

    var ops: List<IntArray> = emptyList()
        private set

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1, 2 -> ops = ops + intArrayOf(if (opcode == 1) 1 else 0, args.int(), args.int(), args.int(), args.int())
        }
    }
}

internal fun regionContains(
    ops: List<IntArray>,
    x: Float,
    y: Float,
): Boolean {
    var inside = false
    for (op in ops) {
        if (x >= op[1] && y >= op[2] && x < op[1] + op[3] && y < op[2] + op[4]) inside = op[0] == 1
    }
    return inside
}

interface SurfaceRole {
    fun onCommit()
}

class PixelStore(
    val width: Int,
    val height: Int,
    val opaque: Boolean,
) {
    var ptr = 0L
        private set

    @Synchronized
    fun ensureAllocated() {
        if (ptr == 0L) ptr = Native.storeAlloc(width, height)
    }

    private var damage: IntArray? = null

    fun addDamage(
        x: Int,
        y: Int,
        w: Int,
        h: Int,
    ) {
        val d = damage
        damage =
            if (d == null) {
                intArrayOf(x, y, x + w, y + h)
            } else {
                intArrayOf(minOf(d[0], x), minOf(d[1], y), maxOf(d[2], x + w), maxOf(d[3], y + h))
            }
    }

    fun takeDamage(): IntArray? = damage.also { damage = null }

    @Synchronized
    fun read(pixels: IntArray): Boolean = ptr != 0L && Native.storeRead(ptr, pixels)

    @Synchronized
    fun free() {
        Native.storeFree(ptr)
        ptr = 0
    }
}

class Surface(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wl_surface"

    private var pendingBuffer: BufferResource? = null
    private var pendingAttach = false
    private var pendingScale = 1
    private var pendingInput: List<IntArray>? = null
    private var pendingInputSet = false
    private var pendingDestination: Pair<Int, Int>? = null
    private var pendingDestinationSet = false
    private var pendingSource: SourceRect? = null
    private var pendingSourceSet = false
    private var pendingAlpha = OPAQUE_ALPHA
    private var pendingContentType = CONTENT_NONE
    private var pendingHdrNits: Int? = null
    private var pendingSetsBarrier = false
    private var pendingWaitsForBarrier = false
    private var pendingTarget: Long? = null

    @Volatile
    var source: SourceRect? = null
        private set

    @Volatile
    var destination: Pair<Int, Int>? = null
        private set

    @Volatile
    var alpha = OPAQUE_ALPHA
        private set

    @Volatile
    var contentType = CONTENT_NONE
        private set

    @Volatile
    var hdrNits: Int? = null
        private set

    internal val videoRate = VideoRate()

    @Volatile
    private var inputRegion: List<IntArray>? = null

    private val pendingDamage = ArrayList<IntArray>()
    private val pendingBufferDamage = ArrayList<IntArray>()
    private val pendingFrames = mutableListOf<Int>()
    private val frames = mutableListOf<Int>()
    private val pendingFeedback = mutableListOf<Feedback>()
    private val feedback = FeedbackQueue()

    @Volatile
    var store: PixelStore? = null
        private set

    @Volatile
    var wsi: WsiContent? = null
        private set

    fun attachExternalWsi() {
        (wsi ?: WsiContent().also { wsi = it }).attachExternal()
    }

    fun detachExternalWsi() {
        wsi?.detachExternal()
    }

    fun presented(frame: WsiFrame) {
        val first = wsi == null
        val content = wsi ?: WsiContent().also { wsi = it }
        if (first) tellPreferredPicture(this)
        if (store != null) replaceStore(null)
        bufferWidth = frame.swapchain.width
        bufferHeight = frame.swapchain.height
        content.add(frame)
        countPicture()
        feedback.frameArrived(frame, System.nanoTime())
        val xdg = role as? XdgSurface
        if (xdg != null) {
            if (!xdg.initialCommitDone) xdg.onCommit()
            if (!xdg.mapped) xdg.onCommit()
        }
    }

    private fun countPicture() {
        if (contentType == CONTENT_VIDEO) videoRate.picture(System.nanoTime())
    }

    private fun closeWsi() {
        val content = wsi ?: return
        content.close()
        wsi = null
        tellPreferredPicture(this)
    }

    var bufferScale = 1
        private set

    var bufferWidth = 0
        private set
    var bufferHeight = 0
        private set

    val contentWidth get() = source?.width ?: (bufferWidth.toFloat() / bufferScale)
    val contentHeight get() = source?.height ?: (bufferHeight.toFloat() / bufferScale)

    val width get() = destination?.first ?: contentWidth.toInt()
    val height get() = destination?.second ?: contentHeight.toInt()

    val bufferSource: SourceRect? get() = source?.scaled(bufferScale)?.within(bufferWidth, bufferHeight)

    fun setDestination(
        width: Int,
        height: Int,
    ) {
        pendingDestination = if (width > 0 && height > 0) width to height else null
        pendingDestinationSet = true
    }

    fun setSource(source: SourceRect?) {
        pendingSource = source
        pendingSourceSet = true
    }

    fun setAlpha(alpha: Int) {
        pendingAlpha = alpha
    }

    fun setContentType(type: Int) {
        pendingContentType = type
    }

    fun setHdr(brightestNits: Int?) {
        pendingHdrNits = brightestNits
    }

    fun setBarrier() {
        pendingSetsBarrier = true
    }

    fun waitForBarrier() {
        pendingWaitsForBarrier = true
    }

    fun showAt(nanos: Long): Boolean {
        if (pendingTarget != null) return false
        pendingTarget = nanos
        return true
    }

    val hasContent get() = bufferWidth > 0

    /** wxWidgets' GL views (PrusaSlicer's 3D view) are a subsurface with an empty input region, for input to go to the widget beneath. */
    fun takesInput(
        x: Float,
        y: Float,
    ) = inputRegion?.let { regionContains(it, x, y) } ?: true

    var role: SurfaceRole? = null

    @Volatile
    var destroyed = false
        private set

    internal val stack = SubsurfaceOrder<Subsurface>()
    val children: List<Subsurface> get() = stack.all

    private var cached: Latched? = null

    private var enteredOutput = false

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> { // attach
                pendingBuffer = client.get<BufferResource>(args.obj())
                pendingAttach = true
            }
            2 -> pendingDamage += intArrayOf(args.int(), args.int(), args.int(), args.int())
            3 -> pendingFrames += args.newId()
            4 -> Unit // set_opaque_region
            5 -> { // set_input_region; the region as it is now, not as it changes later
                pendingInput = args.obj().takeIf { it != 0 }?.let { client.get<Region>(it)?.ops ?: emptyList() }
                pendingInputSet = true
            }
            6 -> commit()
            7 -> Unit // buffer transform
            8 -> pendingScale = args.int().coerceIn(1, 4)
            9 -> pendingBufferDamage += intArrayOf(args.int(), args.int(), args.int(), args.int())
        }
    }

    private class Latched(
        var buffer: BufferResource?,
        var attach: Boolean,
        var scale: Int,
        var destination: Pair<Int, Int>?,
        var destinationSet: Boolean,
        var source: SourceRect?,
        var sourceSet: Boolean,
        var alpha: Int,
        var contentType: Int,
        var hdrNits: Int?,
        var input: List<IntArray>?,
        var inputSet: Boolean,
        val damage: MutableList<IntArray>,
        val bufferDamage: MutableList<IntArray>,
        val frames: MutableList<Int>,
        val feedback: MutableList<Feedback>,
        val constraints: CommitConstraints,
    ) {
        var held = false
            private set

        fun hold(client: Client) {
            buffer = buffer?.takeIf { client.objects[it.id] === it }
            buffer?.keepReadable()
            held = true
        }

        fun drop() {
            if (attach) buffer?.release()
            if (held) buffer?.doneReading()
            feedback.forEach { it.discarded() }
        }

        fun merge(newer: Latched) {
            if (newer.attach) {
                if (attach) buffer?.release()
                feedback.forEach { it.discarded() }
                feedback.clear()
                buffer = newer.buffer
                attach = true
            }
            scale = newer.scale
            alpha = newer.alpha
            contentType = newer.contentType
            hdrNits = newer.hdrNits
            if (newer.destinationSet) {
                destination = newer.destination
                destinationSet = true
            }
            if (newer.sourceSet) {
                source = newer.source
                sourceSet = true
            }
            if (newer.inputSet) {
                input = newer.input
                inputSet = true
            }
            damage += newer.damage
            bufferDamage += newer.bufferDamage
            frames += newer.frames
            feedback += newer.feedback
        }
    }

    private fun latch(): Latched =
        Latched(
            pendingBuffer,
            pendingAttach,
            pendingScale,
            pendingDestination,
            pendingDestinationSet,
            pendingSource,
            pendingSourceSet,
            pendingAlpha,
            pendingContentType,
            pendingHdrNits,
            pendingInput,
            pendingInputSet,
            pendingDamage.toMutableList(),
            pendingBufferDamage.toMutableList(),
            pendingFrames.toMutableList(),
            pendingFeedback.toMutableList(),
            CommitConstraints(pendingSetsBarrier, pendingWaitsForBarrier, pendingTarget),
        ).also {
            pendingSetsBarrier = false
            pendingWaitsForBarrier = false
            pendingTarget = null
            pendingBuffer = null
            pendingAttach = false
            pendingDestinationSet = false
            pendingSourceSet = false
            pendingInputSet = false
            pendingDamage.clear()
            pendingBufferDamage.clear()
            pendingFrames.clear()
            pendingFeedback.clear()
        }

    private fun commit() {
        val latched = latch()
        if ((role as? Subsurface)?.effectiveSync == true) {
            cached?.merge(latched) ?: run { cached = latched }
            return
        }
        val now = System.nanoTime()
        if (held.isEmpty() && !copyingHeld && waitFor(latched, now) == 0L) return show(latched, now)
        latched.hold(client)
        held += latched
        client.server.commitPacer.check(this)
    }

    private val held = ArrayDeque<Latched>()
    private var copyingHeld = false
    private val gate = CommitGate()
    private val copies = AtomicInteger()

    private fun waitFor(
        latched: Latched,
        now: Long,
    ) = gate.waitFor(latched.constraints, now, client.server.presentationTimes.lead)

    private fun show(
        latched: Latched,
        now: Long,
    ) {
        apply(latched)
        gate.applied(latched.constraints, now)
        client.server.toplevelOf(this)?.drew()
    }

    internal fun applyHeld(now: Long): Long? {
        while (true) {
            val next = held.firstOrNull() ?: return null
            if (copies.get() > 0) return COPY_CHECK_NANOS
            val wait = waitFor(next, now)
            if (wait > 0) return wait
            held.removeFirst()
            copyingHeld = true
            show(next, now)
        }
    }

    internal fun heldCopied() {
        copyingHeld = false
    }

    internal val copied get() = copies.get() == 0

    internal fun shownOnce() {
        if (!gate.closed) return
        gate.shown()
        if (held.isNotEmpty()) client.server.commitPacer.check(this)
    }

    fun applyCached() {
        val latched = cached ?: return
        cached = null
        apply(latched)
    }

    fun flushIfDesync() {
        if ((role as? Subsurface)?.effectiveSync == false) applyCached()
        children.forEach { it.surface.flushIfDesync() }
    }

    private fun apply(latched: Latched) {
        val scaleChanged = latched.scale != bufferScale
        bufferScale = latched.scale
        if (latched.destinationSet) destination = latched.destination
        if (latched.sourceSet) source = latched.source
        alpha = latched.alpha
        if (contentType != latched.contentType) videoRate.reset()
        contentType = latched.contentType
        hdrNits = latched.hdrNits
        if (latched.inputSet) inputRegion = latched.input
        if (latched.attach) {
            val buffer = latched.buffer?.takeIf { latched.held || client.objects[it.id] === it }
            if (buffer == null) {
                closeWsi()
                bufferWidth = 0
                bufferHeight = 0
                replaceStore(null)
            } else if (wsi?.external == true) {
                buffer.release()
                if (latched.held) buffer.doneReading()
            } else {
                closeWsi()
                bufferWidth = buffer.width
                bufferHeight = buffer.height
                countPicture()
                upload(buffer, scaleChanged, latched)
                if (latched.held) buffer.doneReading()
            }
        }
        if (latched.attach) feedback.contentReplaced()
        feedback.committed(latched.feedback, wsi?.newest, System.nanoTime())
        frames += latched.frames
        children.forEach {
            it.applyPending()
            it.surface.applyCached()
        }
        if (!enteredOutput) {
            enteredOutput = true
            client.server.outputsOf(client).forEach { send(event(0).obj(it.id)) }
        }
        role?.onCommit()
        client.server.surfaceCommitted(this)
    }

    private fun upload(
        buffer: BufferResource,
        full: Boolean,
        latched: Latched,
    ) {
        val current = store
        val fresh = current == null || current.width != buffer.width || current.height != buffer.height || current.opaque != buffer.opaque
        val target = if (fresh) PixelStore(buffer.width, buffer.height, buffer.opaque) else current
        val rects =
            if (fresh || full) {
                listOf(intArrayOf(0, 0, buffer.width, buffer.height))
            } else {
                damageInBuffer(latched.damage, latched.bufferDamage, buffer.width, buffer.height, bufferScale, source, destination)
            }
        buffer.keepReadable()
        copies.incrementAndGet()
        val batch = client.batch
        batch.add {
            var published = false
            try {
                target.ensureAllocated()
                if (rects.isNotEmpty()) {
                    val flat = IntArray(rects.size * 4)
                    rects.forEachIndexed { i, r -> r.copyInto(flat, i * 4) }
                    synchronized(target) {
                        if (target.ptr != 0L && buffer.copyTo(target, flat, rects.size)) {
                            for (r in rects) target.addDamage(r[0], r[1], r[2], r[3])
                        }
                    }
                }
                if (fresh && !destroyed && bufferWidth == target.width && bufferHeight == target.height) {
                    replaceStore(target)
                    published = true
                }
                batch.changed(this)
            } finally {
                if (fresh && !published) target.free()
                buffer.doneReading()
                buffer.release()
                copies.decrementAndGet()
            }
        }
    }

    private fun replaceStore(next: PixelStore?) {
        val old = store
        store = next
        old?.free()
    }

    fun flushFrames(timeMs: Int) {
        frames.forEach { cb ->
            client.send(Event(cb, 0).uint(timeMs))
            client.send(Event(1, 1).uint(cb))
        }
        frames.clear()
    }

    @Volatile
    internal var asksForTimes = false
        private set

    fun addFeedback(feedback: Feedback) {
        asksForTimes = true
        pendingFeedback += feedback
    }

    internal fun takeShownFeedback() = feedback.takeShown(wsi, System.nanoTime())

    internal fun discardFeedback() = feedback.contentReplaced()

    internal val awaitsFeedback get() = !feedback.isEmpty

    val wantsFrame get() = frames.isNotEmpty()

    override fun onDestroy() {
        destroyed = true
        val renderer = client.server.toplevelOf(this)?.renderer
        (frames + pendingFrames + (cached?.frames ?: emptyList())).forEach { client.send(Event(1, 1).uint(it)) }
        frames.clear()
        pendingFrames.clear()
        discardFeedback()
        (pendingFeedback + (cached?.feedback ?: emptyList())).forEach { it.discarded() }
        pendingFeedback.clear()
        cached = null
        held.forEach { latched ->
            latched.frames.forEach { client.send(Event(1, 1).uint(it)) }
            latched.drop()
        }
        held.clear()
        children.toList().forEach { it.parentDestroyed() }
        replaceStore(null)
        closeWsi()
        bufferWidth = 0
        role = null
        client.server.surfaceDestroyed(this)
        renderer?.requestFrame()
    }
}

private const val SHM_ARGB8888 = 0
private const val SHM_XRGB8888 = 1
private const val SHM_ABGR8888 = 0x34324241
private const val SHM_XBGR8888 = 0x34324258
private val SHM_FORMATS = intArrayOf(SHM_ARGB8888, SHM_XRGB8888, SHM_ABGR8888, SHM_XBGR8888)

class ShmResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wl_shm"

    init {
        SHM_FORMATS.forEach { send(event(0).uint(it)) }
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode == 0) {
            val newId = args.newId()
            val fd = args.fd()
            val size = args.int()
            if (fd < 0) return client.postError(id, INVALID_FD, "create_pool without an fd")
            if (size <= 0) {
                Native.close(fd)
                return client.postError(id, INVALID_STRIDE, "invalid pool size $size")
            }
            val pool = ShmPool(client, newId, fd, size)
            if (pool.ptr == 0L) {
                Native.close(fd)
                return client.postError(id, INVALID_FD, "can't map the pool")
            }
            client.register(pool)
        }
    }

    companion object {
        const val INVALID_FORMAT = 0
        const val INVALID_STRIDE = 1
        const val INVALID_FD = 2
    }
}

class ShmPool(
    client: Client,
    id: Int,
    private val fd: Int,
    size: Int,
) : Resource(client, id, 1) {
    override val iface = "wl_shm_pool"

    @Volatile
    var size = size
        private set

    @Volatile
    var ptr = Native.mmap(fd, size)
        private set

    private val refs = AtomicInteger(1)

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> {
                val newId = args.newId()
                val offset = args.int()
                val width = args.int()
                val height = args.int()
                val stride = args.int()
                val format = args.uint()
                if (format !in SHM_FORMATS) return client.postError(id, ShmResource.INVALID_FORMAT, "unsupported format $format")
                if (width <= 0 || height <= 0 || stride < width.toLong() * 4 || offset < 0 || offset.toLong() + stride.toLong() * height > size) {
                    return client.postError(id, ShmResource.INVALID_STRIDE, "invalid buffer ${width}x$height stride $stride offset $offset")
                }
                ref()
                client.register(ShmBuffer(client, newId, this, offset, width, height, stride, format))
            }
            1 -> destroy()
            2 -> {
                val newSize = args.int()
                if (newSize > size) synchronized(this) {
                    val grown = Native.mmap(fd, newSize)
                    if (grown == 0L) return client.postError(id, ShmResource.INVALID_FD, "can't map the pool")
                    Native.munmap(ptr, size)
                    ptr = grown
                    size = newSize
                }
            }
        }
    }

    override fun onDestroy() = unref()

    fun ref() {
        refs.incrementAndGet()
    }

    fun unref() {
        if (refs.decrementAndGet() == 0) {
            synchronized(this) {
                Native.munmap(ptr, size)
                ptr = 0
            }
            Native.close(fd)
        }
    }
}

abstract class BufferResource(
    client: Client,
    id: Int,
) : Resource(client, id, 1) {
    override val iface = "wl_buffer"

    abstract val width: Int
    abstract val height: Int
    abstract val opaque: Boolean

    abstract fun copyTo(
        store: PixelStore,
        flat: IntArray,
        count: Int,
    ): Boolean

    open fun keepReadable() = Unit

    open fun doneReading() = Unit

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        if (opcode != 0) return
        destroyed = true
        destroy()
    }

    @Volatile
    private var destroyed = false

    fun release() {
        if (client.alive && !destroyed) send(event(0))
    }
}

class ShmBuffer(
    client: Client,
    id: Int,
    private val pool: ShmPool,
    private val offset: Int,
    override val width: Int,
    override val height: Int,
    private val stride: Int,
    private val format: Int,
) : BufferResource(client, id) {
    override val opaque get() = format == SHM_XRGB8888 || format == SHM_XBGR8888

    override fun keepReadable() = pool.ref()

    override fun doneReading() = pool.unref()

    override fun copyTo(
        store: PixelStore,
        flat: IntArray,
        count: Int,
    ): Boolean =
        synchronized(pool) {
            // A buggy client can resize a pool smaller than a buffer.
            if (pool.ptr == 0L || offset + stride.toLong() * height > pool.size) return false
            Native.storeCopy(pool.ptr, offset, stride, format, store.ptr, flat, count) == 0
        }

    override fun onDestroy() = pool.unref()
}

class SubcompositorResource(
    client: Client,
    id: Int,
    version: Int,
) : Resource(client, id, version) {
    override val iface = "wl_subcompositor"

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                val newId = args.newId()
                val surface = client.get<Surface>(args.obj()) ?: return
                val parent = client.get<Surface>(args.obj()) ?: return
                if (surface === parent || surface.isAncestorOf(parent)) return client.postError(id, 0, "subsurface would be its own ancestor")
                if (surface.role is Subsurface) return client.postError(id, 0, "the surface is a subsurface already")
                if (parent.depth() + 1 + surface.height() > MAX_NESTING) return client.postError(id, 0, "subsurfaces nested too deep")
                client.register(Subsurface(client, newId, surface, parent))
            }
        }
    }

    private fun Surface.isAncestorOf(other: Surface): Boolean = children.any { it.surface === other || it.surface.isAncestorOf(other) }

    private fun Surface.depth(): Int = generateSequence(this) { (it.role as? Subsurface)?.parent }.take(MAX_NESTING + 2).count() - 1

    private fun Surface.height(): Int = children.maxOfOrNull { it.surface.height() + 1 } ?: 0
}

class Subsurface(
    client: Client,
    id: Int,
    val surface: Surface,
    parent: Surface,
) : Resource(client, id, 1),
    SurfaceRole {
    override val iface = "wl_subsurface"

    private class StackOp(
        val above: Boolean,
        val sibling: Subsurface?,
    )

    var parent: Surface? = parent
        private set

    var x = 0
        private set
    var y = 0
        private set
    private var pendingX = 0
    private var pendingY = 0
    private val pendingStack = ArrayList<StackOp>()
    private var sync = true

    val effectiveSync: Boolean get() = sync || (parent?.role as? Subsurface)?.effectiveSync == true

    init {
        surface.role = this
        parent.stack.add(this)
    }

    override fun request(
        opcode: Int,
        args: Args,
    ) {
        when (opcode) {
            0 -> destroy()
            1 -> {
                pendingX = args.int()
                pendingY = args.int()
            }
            2, 3 -> restack(opcode == 2, args.obj())
            4 -> sync = true
            5 -> {
                sync = false
                surface.flushIfDesync()
            }
        }
    }

    private fun restack(
        above: Boolean,
        siblingId: Int,
    ) {
        val target = client.get<Surface>(siblingId) ?: return
        val owner = parent ?: return
        val sibling = owner.children.firstOrNull { it.surface === target }
        if (target !== owner && sibling == null) return client.postError(id, BAD_SURFACE, "the sibling is not the parent or one of its subsurfaces")
        pendingStack += StackOp(above, sibling)
    }

    override fun onCommit() = Unit

    fun applyPending() {
        x = pendingX
        y = pendingY
        val owner = parent
        if (owner != null) {
            for (op in pendingStack) {
                if (op.above) owner.stack.placeAbove(this, op.sibling) else owner.stack.placeBelow(this, op.sibling)
            }
        }
        pendingStack.clear()
    }

    fun parentDestroyed() {
        parent?.stack?.remove(this)
        parent = null
    }

    override fun onDestroy() {
        val renderer = parent?.let { client.server.toplevelOf(it) }?.renderer
        parent?.stack?.remove(this)
        if (surface.role === this) surface.role = null
        renderer?.requestFrame()
    }

    private companion object {
        const val BAD_SURFACE = 0
    }
}
