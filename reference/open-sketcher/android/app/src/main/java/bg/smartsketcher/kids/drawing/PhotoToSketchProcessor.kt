package bg.smartsketcher.kids.drawing

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import bg.smartsketcher.kids.ble.SketcherProtocol
import kotlin.math.abs
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Pure-Kotlin offline image-to-tracing-sketch converter (zero native OpenCV dependency).
 *
 * Converts any Android gallery photo into a high-contrast 160x128 black-on-white tracing
 * frame (Sobel edge + adaptive luminance blend) suitable for direct projection on
 * smART sketcher 2.0 without any account or internet access.
 */
object PhotoToSketchProcessor {

    fun photoToTracingActivity(
        source: Bitmap,
        titleBg: String = "Снимка за прерисуване",
        titleEn: String = "Photo Sketch",
    ): DrawingActivity {
        val fitted = fitToCanvas160x128(source)
        val sketch = extractHighContrastSketch(fitted)
        val id = "photo_${System.currentTimeMillis()}"
        return DrawingActivity(
            id = id,
            titleBg = titleBg,
            titleEn = titleEn,
            steps = listOf(
                RenderedStep(
                    stepNumber = 1,
                    instructionBg = "Прерисувай контурите от снимката.",
                    instructionEn = "Trace the outlines from the photo.",
                    bitmap = sketch,
                ),
                RenderedStep(
                    stepNumber = 2,
                    instructionBg = "Оцветяване по оригиналната снимка.",
                    instructionEn = "Color in using the original photo.",
                    bitmap = fitted,
                ),
            ),
            source = "gallery-photo",
        )
    }

    private fun fitToCanvas160x128(source: Bitmap): Bitmap {
        val w = SketcherProtocol.WIDTH
        val h = SketcherProtocol.HEIGHT
        val scale = min((w - 8).toFloat() / source.width, (h - 8).toFloat() / source.height)
        val dstW = (source.width * scale).toInt().coerceAtLeast(1)
        val dstH = (source.height * scale).toInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(source, dstW, dstH, true)

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(scaled, (w - dstW) / 2f, (h - dstH) / 2f, null)
        if (scaled !== source) scaled.recycle()
        return out
    }

    private fun extractHighContrastSketch(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val pixels = IntArray(w * h)
        src.getPixels(pixels, 0, w, 0, 0, w, h)

        val gray = IntArray(w * h)
        for (i in pixels.indices) {
            val c = pixels[i]
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            gray[i] = (0.299 * r + 0.587 * g + 0.114 * b).toInt()
        }

        // Check if input is already clean line art (high ratio of very bright pixels)
        val whitePixels = gray.count { it > 225 }
        val isLineArt = whitePixels > (w * h * 0.65)

        val outPixels = IntArray(w * h) { Color.WHITE }
        if (isLineArt) {
            for (i in gray.indices) {
                outPixels[i] = if (gray[i] < 175) Color.BLACK else Color.WHITE
            }
        } else {
            // Sobel edge magnitude + dark-line emphasis
            for (y in 1 until h - 1) {
                for (x in 1 until w - 1) {
                    val tl = gray[(y - 1) * w + (x - 1)]
                    val tc = gray[(y - 1) * w + x]
                    val tr = gray[(y - 1) * w + (x + 1)]
                    val ml = gray[y * w + (x - 1)]
                    val mr = gray[y * w + (x + 1)]
                    val bl = gray[(y + 1) * w + (x - 1)]
                    val bc = gray[(y + 1) * w + x]
                    val br = gray[(y + 1) * w + (x + 1)]

                    val gx = -tl + tr - 2 * ml + 2 * mr - bl + br
                    val gy = -tl - 2 * tc - tr + bl + 2 * bc + br
                    val mag = sqrt((gx * gx + gy * gy).toDouble())
                    val isEdge = mag > 78.0 || (gray[y * w + x] < 55 && abs(gx) + abs(gy) > 25)
                    outPixels[y * w + x] = if (isEdge) Color.BLACK else Color.WHITE
                }
            }
        }

        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(outPixels, 0, w, 0, 0, w, h)
        }
    }
}
