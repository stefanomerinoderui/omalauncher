package dev.omalauncher.wayland

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.SurfaceTexture
import android.os.Build
import android.util.Log
import android.view.Surface
import android.view.TextureView
import android.view.ViewGroup
import androidx.annotation.MainThread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

private const val TAG = "bgra"
private const val SIZE = 8
private const val DRAWN = 0xFFF08010.toInt()
private const val UNTOUCHED = Color.TRANSPARENT
private const val TOLERANCE = 8
private const val WAIT_MS = 2000L

enum class BgraCheck { Works, Broken, Unknown }

internal fun appsDrawWithOpenGl(
    renderer: String,
    vulkanByDefault: String,
): Boolean = if (renderer.isEmpty()) vulkanByDefault != "true" && vulkanByDefault != "1" else renderer != "skiavk"

internal fun bgraVerdict(pixel: Int): BgraCheck {
    val close = listOf(0, 8, 16, 24).all { abs((pixel ushr it and 0xff) - (DRAWN ushr it and 0xff)) <= TOLERANCE }
    return if (close) BgraCheck.Works else BgraCheck.Broken
}

/**
 * Android's app drawing library and its SurfaceFlinger are built from the same Skia. Where SurfaceFlinger aborts on a
 * BGRA buffer, a TextureView only stays empty, as long as apps are drawn with OpenGL too.
 */
@MainThread
suspend fun checkBgra(root: ViewGroup): BgraCheck {
    val drawn =
        if (appsDrawWithOpenGl(Native.systemProperty("debug.hwui.renderer"), Native.systemProperty("ro.hwui.use_vulkan"))) drawBgra(root) else BgraCheck.Unknown
    return if (drawn == BgraCheck.Unknown && fixedInThisAndroid()) BgraCheck.Works else drawn
}

@MainThread
private suspend fun drawBgra(root: ViewGroup): BgraCheck {
    val available = CompletableDeferred<SurfaceTexture>()
    val view = TextureView(root.context)
    view.surfaceTextureListener = SurfaceArrival(available)
    root.addView(view, ViewGroup.LayoutParams(SIZE, SIZE))
    try {
        val texture = withTimeoutOrNull(WAIT_MS) { available.await() } ?: return BgraCheck.Unknown
        val surface = Surface(texture)
        val posted = Native.postBgraColor(surface, SIZE, SIZE, DRAWN)
        surface.release()
        if (!posted) return BgraCheck.Unknown
        val picture = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888).apply { eraseColor(UNTOUCHED) }
        view.getBitmap(picture)
        val pixel = picture.getPixel(SIZE / 2, SIZE / 2)
        return bgraVerdict(pixel).also { Log.i(TAG, "drew ${Integer.toHexString(pixel)}: $it") }
    } finally {
        root.removeView(view)
    }
}

private fun fixedInThisAndroid(): Boolean =
    Build.VERSION.SDK_INT >= Build.VERSION_CODES.BAKLAVA && Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1

private class SurfaceArrival(
    private val available: CompletableDeferred<SurfaceTexture>,
) : TextureView.SurfaceTextureListener {
    override fun onSurfaceTextureAvailable(
        texture: SurfaceTexture,
        width: Int,
        height: Int,
    ) {
        available.complete(texture)
    }

    override fun onSurfaceTextureSizeChanged(
        texture: SurfaceTexture,
        width: Int,
        height: Int,
    ) = Unit

    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean = true

    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
}
