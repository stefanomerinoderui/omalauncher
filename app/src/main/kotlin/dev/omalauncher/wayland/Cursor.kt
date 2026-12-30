package dev.omalauncher.wayland

import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import java.nio.IntBuffer

sealed interface CursorShape {
    data object System : CursorShape

    data object Hidden : CursorShape

    data class Named(
        val pointerIconType: Int,
    ) : CursorShape

    class Picture(
        val bitmap: Bitmap,
        val width: Int,
        val height: Int,
        val hotspotX: Int,
        val hotspotY: Int,
    ) : CursorShape
}

class CursorRole(
    private val surface: Surface,
) : SurfaceRole {
    private var hotspotX = 0
    private var hotspotY = 0

    fun use(
        hotspotX: Int,
        hotspotY: Int,
    ) {
        this.hotspotX = hotspotX
        this.hotspotY = hotspotY
        contentChanged()
    }

    override fun onCommit() {
        if (!surface.hasContent) contentChanged()
    }

    fun contentChanged() {
        if (surface.client.cursorRole === this) surface.client.showCursor(shape())
    }

    private fun shape(): CursorShape {
        val store = surface.store ?: return CursorShape.Hidden
        val pixels = IntArray(store.width * store.height)
        if (store.width > MAX_SIZE || store.height > MAX_SIZE || !store.read(pixels)) return CursorShape.System
        val bitmap = createBitmap(store.width, store.height)
        bitmap.copyPixelsFromBuffer(IntBuffer.wrap(pixels))
        return CursorShape.Picture(bitmap, surface.width, surface.height, hotspotX, hotspotY)
    }

    private companion object {
        const val MAX_SIZE = 512
    }
}

internal fun cursorScale(
    height: Int,
    windowScale: Float,
    outputScale: Int,
): Float = if (height * windowScale < SMALLEST_CURSOR * outputScale) windowScale * outputScale else windowScale

private const val SMALLEST_CURSOR = 16
