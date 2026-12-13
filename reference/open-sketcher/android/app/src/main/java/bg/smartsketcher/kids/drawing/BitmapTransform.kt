package bg.smartsketcher.kids.drawing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import bg.smartsketcher.kids.ble.SketcherProtocol

/**
 * Pure-Kotlin transform state for Trace-Assist Zoom (0.6x..1.5x) and 90° Rotation on the
 * 160x128 projector frame.
 */
data class FrameTransform(
    val scale: Float = 1.0f,
    val rotationDeg: Int = 0,
) {
    val isIdentity: Boolean
        get() = kotlin.math.abs(scale - 1.0f) < 0.01f && ((rotationDeg % 360) + 360) % 360 == 0

    fun zoomedIn(): FrameTransform = copy(scale = clampScale(scale + STEP_SCALE))
    fun zoomedOut(): FrameTransform = copy(scale = clampScale(scale - STEP_SCALE))
    fun rotatedCw(): FrameTransform = copy(rotationDeg = (rotationDeg + 90) % 360)
    fun reset(): FrameTransform = FrameTransform()

    companion object {
        const val MIN_SCALE = 0.6f
        const val MAX_SCALE = 1.5f
        const val STEP_SCALE = 0.15f

        fun clampScale(raw: Float): Float = raw.coerceIn(MIN_SCALE, MAX_SCALE)
    }
}

object BitmapTransform {
    fun apply(source: Bitmap, transform: FrameTransform): Bitmap {
        if (transform.isIdentity && source.width == SketcherProtocol.WIDTH && source.height == SketcherProtocol.HEIGHT) {
            return source
        }
        val out = Bitmap.createBitmap(SketcherProtocol.WIDTH, SketcherProtocol.HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)

        val cx = SketcherProtocol.WIDTH / 2f
        val cy = SketcherProtocol.HEIGHT / 2f
        val matrix = Matrix().apply {
            postTranslate(-source.width / 2f, -source.height / 2f)
            postRotate(transform.rotationDeg.toFloat())
            // When rotated 90 or 270 degrees, fit the 160px width comfortably inside 128px height first
            val baseFit = if ((transform.rotationDeg % 180) != 0) {
                SketcherProtocol.HEIGHT.toFloat() / SketcherProtocol.WIDTH.toFloat()
            } else {
                1f
            }
            val effScale = transform.scale * baseFit
            postScale(effScale, effScale)
            postTranslate(cx, cy)
        }
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(source, matrix, paint)
        return out
    }
}
