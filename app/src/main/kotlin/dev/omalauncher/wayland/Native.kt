package dev.omalauncher.wayland

import android.view.Surface
import androidx.annotation.WorkerThread
import java.nio.ByteBuffer

/** cpp/wlbridge.c. Negative int results are -errno; 0 pointers mean failure. */
object Native {
    init {
        System.loadLibrary("wlbridge")
        installSigbusGuard()
    }

    @JvmStatic external fun listen(path: String): Int

    @JvmStatic external fun accept(fd: Int): Int

    @JvmStatic external fun recv(fd: Int, buf: ByteBuffer, off: Int, fds: IntArray): Int

    @JvmStatic external fun send(fd: Int, buf: ByteBuffer, len: Int, fds: IntArray, nfds: Int): Int

    @JvmStatic external fun close(fd: Int)

    @JvmStatic external fun shutdown(fd: Int)

    @JvmStatic external fun openReadOnly(path: String): Int

    @JvmStatic external fun mmap(fd: Int, size: Int): Long

    @JvmStatic external fun munmap(ptr: Long, size: Int)

    @JvmStatic private external fun installSigbusGuard()

    @JvmStatic external fun storeAlloc(width: Int, height: Int): Long

    @JvmStatic external fun storeFree(ptr: Long)

    @JvmStatic external fun storeRead(ptr: Long, out: IntArray): Boolean

    @JvmStatic external fun storeFill(ptr: Long, abgr: Int)

    @JvmStatic external fun storeCopy(shm: Long, offset: Int, stride: Int, format: Int, store: Long, rects: IntArray, count: Int): Int

    @JvmStatic external fun windowCreate(surface: Surface, width: Int, height: Int, translucent: Boolean): Long

    @JvmStatic external fun windowResize(window: Long, width: Int, height: Int): Boolean

    @JvmStatic external fun windowRelease(window: Long)

    @JvmStatic external fun windowBegin(window: Long): Long

    @JvmStatic external fun windowCanary(window: Long): Long

    @JvmStatic external fun windowClear(window: Long, dirty: IntArray, fills: IntArray, count: Int, background: Int)

    @JvmStatic external fun storeOpaque(store: Long): Boolean

    @JvmStatic external fun windowBlit(window: Long, store: Long, x: Int, y: Int, width: Int, height: Int, opaque: Boolean, alpha: Int, sourceX: Int, sourceY: Int, sourceWidth: Int, sourceHeight: Int)

    @JvmStatic external fun wsiListen(path: String): Int

    @JvmStatic external fun peerPid(fd: Int): Int

    @JvmStatic external fun wsiReceive(fd: Int, out: IntArray, modifiers: LongArray): Boolean

    @JvmStatic external fun wsiCreate(
        fd: Int,
        width: Int,
        height: Int,
        count: Int,
        v2: Boolean,
        vkFormat: Int,
        hdr10: Boolean,
        modifiers: LongArray,
        modifierCount: Int,
    ): Long

    @JvmStatic external fun wsiRelease(swapchain: Long, index: Int, fence: Int)

    @JvmStatic external fun wsiShown(swapchain: Long, id: Long)

    @JvmStatic external fun tenBitBuffers(): Boolean

    @JvmStatic external fun scrgbBuffers(): Boolean

    @JvmStatic external fun wsiAnswer(fd: Int, shows: Int)

    @JvmStatic external fun wsiHdrMetadata(swapchain: Long, words: IntArray, first: Int)

    @JvmStatic external fun wsiFree(swapchain: Long)

    @JvmStatic external fun windowPresent(
        window: Long,
        swapchain: Long,
        index: Int,
        fence: Int,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        alpha: Int,
        queued: Boolean,
        presentedToken: Long,
        hdrNits: Int,
    ): Boolean

    @WorkerThread
    @JvmStatic external fun nextPresented(out: LongArray): Boolean

    @JvmStatic external fun windowHidePlane(window: Long)

    @JvmStatic external fun windowOverlayBegin(window: Long, width: Int, height: Int, bounds: IntArray): Boolean

    @JvmStatic external fun windowOverlayBlit(
        window: Long,
        store: Long,
        x: Int,
        y: Int,
        width: Int,
        height: Int,
        opaque: Boolean,
        alpha: Int,
        sourceX: Int,
        sourceY: Int,
        sourceWidth: Int,
        sourceHeight: Int,
    )

    @JvmStatic external fun windowOverlayEnd(window: Long)

    @JvmStatic external fun windowHideOverlay(window: Long)

    @JvmStatic external fun windowBlitBuffer(window: Long, swapchain: Long, index: Int, fence: Int, x: Int, y: Int, width: Int, height: Int, alpha: Int)

    @JvmStatic external fun windowEnd(window: Long)

    @JvmStatic external fun postBgraColor(surface: Surface, width: Int, height: Int, argb: Int): Boolean

    @JvmStatic external fun systemProperty(name: String): String
}
