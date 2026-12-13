package bg.smartsketcher.kids.drawing

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import bg.smartsketcher.kids.ble.SketcherProtocol
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max
import kotlin.math.min

data class WorksheetEntry(
    val title: String,
    val url: String,
    val site: String = "thinkabara",
)

/**
 * Pure-Kotlin helper for detecting bordered grid panels (e.g. 2x3 or 3x2) inside
 * printable step-by-step drawing worksheets, separated for JVM unit testing.
 */
object WorksheetGridMath {
    data class PanelBox(val left: Int, val top: Int, val right: Int, val bottom: Int) {
        val width: Int get() = (right - left).coerceAtLeast(0)
        val height: Int get() = (bottom - top).coerceAtLeast(0)
    }

    fun findContiguousBands(mask: BooleanArray, minLen: Int = 1): List<IntRange> {
        val bands = ArrayList<IntRange>()
        var start = -1
        for (i in mask.indices) {
            if (mask[i]) {
                if (start < 0) start = i
            } else if (start >= 0) {
                if (i - start >= minLen) bands.add(start until i)
                start = -1
            }
        }
        if (start >= 0 && mask.size - start >= minLen) {
            bands.add(start until mask.size)
        }
        return bands
    }

    /**
     * Split a multi-panel worksheet into row-major PanelBoxes using detected dark horizontal
     * and vertical separator lines, with a smart 2x3 / 3x2 fallback when borders are subtle.
     */
    fun computePanelsFromLineDensity(
        width: Int,
        height: Int,
        rowDarkRatio: FloatArray,
        colDarkRatio: FloatArray,
    ): List<PanelBox> {
        val hMask = BooleanArray(height) { rowDarkRatio[it] >= 0.42f }
        val vMask = BooleanArray(width) { colDarkRatio[it] >= 0.35f }
        val hBands = findContiguousBands(hMask, minLen = 1)
        val vBands = findContiguousBands(vMask, minLen = 1)

        if (hBands.size >= 2 && vBands.size >= 2) {
            val panels = ArrayList<PanelBox>()
            for (r in 0 until hBands.size - 1) {
                val top = hBands[r].last + 1
                val bottom = hBands[r + 1].first
                if (bottom - top < (height * 0.14f).toInt()) continue
                for (c in 0 until vBands.size - 1) {
                    val left = vBands[c].last + 1
                    val right = vBands[c + 1].first
                    if (right - left < (width * 0.18f).toInt()) continue
                    panels.add(PanelBox(left, top, right, bottom))
                }
            }
            if (panels.size in 2..9) return panels
        }

        // Smart aspect-based fallback (skip top 14% title header + outer 4% margins)
        val topStart = (height * 0.14f).toInt()
        val usableH = (height * 0.82f).toInt().coerceAtLeast(1)
        val leftStart = (width * 0.04f).toInt()
        val usableW = (width * 0.92f).toInt().coerceAtLeast(1)
        val (cols, rows) = if (height >= width) 2 to 3 else 3 to 2
        val cellW = usableW / cols
        val cellH = usableH / rows
        val out = ArrayList<PanelBox>(rows * cols)
        for (r in 0 until rows) {
            for (c in 0 until cols) {
                val l = leftStart + c * cellW
                val t = topStart + r * cellH
                out.add(PanelBox(l, t, l + cellW, t + cellH))
            }
        }
        return out
    }
}

/**
 * Polite in-app worksheet browser & multi-panel step extractor.
 *
 * - Fetches free Thinkabara step-by-step worksheet listings (honoring honest UA and stopping
 *   cleanly on HTTP 429/401/403 or anti-bot pages — never bypassing gates).
 * - Splits multi-panel sheets into aligned 160x128 black+red step frames ready for projection.
 */
object WorksheetImporter {
    private const val USER_AGENT = "OpenSketcherAndroid/1.0 (+personal-use)"
    private const val THINKABARA_INDEX = "https://thinkabara.com/how-to-draw"
    private val NEW_COLOR = Color.rgb(225, 20, 20)

    private val LINK_REGEX = Regex(
        """<a\s+[^>]*href=["']([^"']*?/how-to-draw/([a-z0-9-]+))["'][^>]*>(.*?)</a>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val IMG_REGEX = Regex(
        """<img\s+[^>]*src=["']([^"']+/how-to-draw/[^"']+\.(?:webp|png|jpe?g))["']""",
        setOf(RegexOption.IGNORE_CASE),
    )
    private val TAG_STRIP = Regex("<[^>]+>")

    suspend fun fetchThinkabaraCatalog(): List<WorksheetEntry> = withContext(Dispatchers.IO) {
        val html = politeGetText(THINKABARA_INDEX)
        val seen = LinkedHashSet<String>()
        val items = ArrayList<WorksheetEntry>()
        for (m in LINK_REGEX.findAll(html)) {
            val rawHref = m.groupValues[1]
            val slug = m.groupValues[2].lowercase()
            val url = resolveUrl(THINKABARA_INDEX, rawHref)
            if (!seen.add(url)) continue
            val text = TAG_STRIP.replace(m.groupValues[3], " ")
                .replace(Regex("\\s+"), " ")
                .trim()
            val title = text.ifBlank {
                slug.split('-').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
            }
            items.add(WorksheetEntry(title = title.take(64), url = url, site = "thinkabara"))
        }
        items
    }

    suspend fun importWorksheetFromUrl(url: String, preferredTitle: String? = null): DrawingActivity =
        withContext(Dispatchers.IO) {
            val trimmed = url.trim()
            require(trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
                "Invalid URL"
            }
            val lowPath = URL(trimmed).path.lowercase()
            val imgBytes: ByteArray
            val resolvedTitle: String

            if (lowPath.endsWith(".png") || lowPath.endsWith(".jpg") ||
                lowPath.endsWith(".jpeg") || lowPath.endsWith(".webp")
            ) {
                imgBytes = politeGetBytes(trimmed)
                resolvedTitle = preferredTitle?.takeIf { it.isNotBlank() }
                    ?: trimmed.substringAfterLast('/').substringBefore('.').replace('-', ' ').replace('_', ' ')
                        .replaceFirstChar { it.uppercase() }
            } else {
                val html = politeGetText(trimmed)
                val imgUrl = findWorksheetImageUrl(trimmed, html)
                    ?: throw IllegalStateException("No step-by-step worksheet image found on that page.")
                imgBytes = politeGetBytes(imgUrl)
                resolvedTitle = preferredTitle?.takeIf { it.isNotBlank() }
                    ?: trimmed.trimEnd('/').substringAfterLast('/').replace('-', ' ')
                        .replaceFirstChar { it.uppercase() }
            }

            val rawBmp = BitmapFactory.decodeByteArray(imgBytes, 0, imgBytes.size)
                ?: throw IllegalStateException("Could not decode worksheet image.")
            try {
                extractStepsFromWorksheetBitmap(rawBmp, resolvedTitle)
            } finally {
                rawBmp.recycle()
            }
        }

    private fun findWorksheetImageUrl(pageUrl: String, html: String): String? {
        for (m in IMG_REGEX.findAll(html)) {
            val candidate = resolveUrl(pageUrl, m.groupValues[1])
            if ("-thumb" !in candidate.lowercase()) return candidate
        }
        val genericImg = Regex(
            """<img\s+[^>]*src=["']([^"']+\.(?:webp|png|jpe?g))["']""",
            RegexOption.IGNORE_CASE,
        )
        for (m in genericImg.findAll(html)) {
            val c = resolveUrl(pageUrl, m.groupValues[1])
            val low = c.lowercase()
            if (listOf("logo", "icon", "avatar", "-thumb", "150x150").none { it in low }) {
                return c
            }
        }
        return null
    }

    private fun extractStepsFromWorksheetBitmap(sheet: Bitmap, title: String): DrawingActivity {
        // Downscale huge sheets to max 1000px wide for fast, low-memory mobile processing
        val maxDim = 960
        val work = if (max(sheet.width, sheet.height) > maxDim) {
            val s = maxDim.toFloat() / max(sheet.width, sheet.height)
            Bitmap.createScaledBitmap(
                sheet,
                (sheet.width * s).toInt().coerceAtLeast(1),
                (sheet.height * s).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            sheet
        }

        try {
            val w = work.width
            val h = work.height
            val pixels = IntArray(w * h)
            work.getPixels(pixels, 0, w, 0, 0, w, h)

            val rowDark = FloatArray(h)
            val colDark = FloatArray(w)
            for (y in 0 until h) {
                var darkInRow = 0
                val rowOff = y * w
                for (x in 0 until w) {
                    if (isDarkPixel(pixels[rowOff + x], threshold = 165)) {
                        darkInRow++
                        colDark[x] += 1f
                    }
                }
                rowDark[y] = darkInRow.toFloat() / w
            }
            for (x in 0 until w) colDark[x] /= h

            val boxes = WorksheetGridMath.computePanelsFromLineDensity(w, h, rowDark, colDark)
            val panelBitmaps = ArrayList<Bitmap>(boxes.size)

            for (b in boxes) {
                val padX = (b.width * 0.04f).toInt().coerceAtLeast(2)
                val padY = (b.height * 0.04f).toInt().coerceAtLeast(2)
                val l = (b.left + padX).coerceIn(0, w - 1)
                val t = (b.top + padY).coerceIn(0, h - 1)
                val r = (b.right - padX).coerceIn(l + 1, w)
                val bt = (b.bottom - padY).coerceIn(t + 1, h)
                val cw = r - l
                val ch = bt - t
                if (cw < 20 || ch < 20) continue

                val cropped = Bitmap.createBitmap(work, l, t, cw, ch)
                stripCornerStepBadge(cropped)
                if (countInkPixels(cropped) > 25) {
                    panelBitmaps.add(cropped)
                } else {
                    cropped.recycle()
                }
            }

            if (panelBitmaps.isEmpty()) {
                return PhotoToSketchProcessor.photoToTracingActivity(work, titleBg = title, titleEn = title)
            }

            // Compute shared crop bbox from the final (most complete) panel for exact alignment
            val refBbox = computeInkBounds(panelBitmaps.last())
            val outSteps = ArrayList<RenderedStep>(panelBitmaps.size)
            var prevMask: BooleanArray? = null

            for ((idx, panel) in panelBitmaps.withIndex()) {
                val aligned = fitCroppedTo160x128(panel, refBbox)
                val mask = extractBinaryInkMask(aligned)
                val colored = renderTwoToneFromMasks(mask, prevMask, highlightNew = idx > 0)
                aligned.recycle()
                panel.recycle()
                prevMask = mask

                val stepNum = idx + 1
                val total = panelBitmaps.size
                outSteps.add(
                    RenderedStep(
                        stepNumber = stepNum,
                        instructionBg = "Стъпка $stepNum от $total — следвай червените линии!",
                        instructionEn = "Step $stepNum of $total — trace the red lines!",
                        bitmap = colored,
                    )
                )
            }

            return DrawingActivity(
                id = "ws_${System.currentTimeMillis()}",
                titleBg = title,
                titleEn = title,
                steps = outSteps,
                source = "worksheet",
            )
        } finally {
            if (work !== sheet) work.recycle()
        }
    }

    private fun stripCornerStepBadge(panel: Bitmap) {
        // Erase top-left 17%x17% circled step number badge cleanly
        val bw = (panel.width * 0.18f).toInt().coerceAtLeast(8)
        val bh = (panel.height * 0.18f).toInt().coerceAtLeast(8)
        val white = IntArray(bw * bh) { Color.WHITE }
        panel.setPixels(white, 0, bw, 0, 0, bw, bh)
    }

    private fun computeInkBounds(bmp: Bitmap): Rect {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        var minX = w
        var minY = h
        var maxX = 0
        var maxY = 0
        for (y in 0 until h) {
            val row = y * w
            for (x in 0 until w) {
                if (isDarkPixel(px[row + x], threshold = 185)) {
                    if (x < minX) minX = x
                    if (x > maxX) maxX = x
                    if (y < minY) minY = y
                    if (y > maxY) maxY = y
                }
            }
        }
        if (minX >= maxX || minY >= maxY) return Rect(0, 0, w, h)
        val pad = max(4, (min(w, h) * 0.04f).toInt())
        return Rect(
            (minX - pad).coerceAtLeast(0),
            (minY - pad).coerceAtLeast(0),
            (maxX + pad + 1).coerceAtMost(w),
            (maxY + pad + 1).coerceAtMost(h),
        )
    }

    private fun fitCroppedTo160x128(panel: Bitmap, ref: Rect): Bitmap {
        val srcRect = Rect(
            ref.left.coerceIn(0, panel.width - 1),
            ref.top.coerceIn(0, panel.height - 1),
            ref.right.coerceIn(1, panel.width),
            ref.bottom.coerceIn(1, panel.height),
        )
        val cw = (srcRect.width()).coerceAtLeast(1)
        val ch = (srcRect.height()).coerceAtLeast(1)
        val targetW = SketcherProtocol.WIDTH - 12
        val targetH = SketcherProtocol.HEIGHT - 10
        val scale = min(targetW.toFloat() / cw, targetH.toFloat() / ch)
        val dstW = (cw * scale).toInt().coerceAtLeast(1)
        val dstH = (ch * scale).toInt().coerceAtLeast(1)
        val dstL = (SketcherProtocol.WIDTH - dstW) / 2
        val dstT = (SketcherProtocol.HEIGHT - dstH) / 2

        val out = Bitmap.createBitmap(SketcherProtocol.WIDTH, SketcherProtocol.HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(panel, srcRect, Rect(dstL, dstT, dstL + dstW, dstT + dstH), null)
        return out
    }

    private fun extractBinaryInkMask(bmp: Bitmap): BooleanArray {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        return BooleanArray(w * h) { isDarkPixel(px[it], threshold = 185) }
    }

    private fun renderTwoToneFromMasks(cur: BooleanArray, prev: BooleanArray?, highlightNew: Boolean): Bitmap {
        val w = SketcherProtocol.WIDTH
        val h = SketcherProtocol.HEIGHT
        val out = IntArray(w * h) { Color.WHITE }

        for (y in 0 until h) {
            for (x in 0 until w) {
                val idx = y * w + x
                if (!cur[idx]) continue
                if (!highlightNew || prev == null) {
                    out[idx] = Color.BLACK
                } else {
                    var nearPrev = false
                    for (dy in -1..1) {
                        val ny = y + dy
                        if (ny !in 0 until h) continue
                        for (dx in -1..1) {
                            val nx = x + dx
                            if (nx !in 0 until w) continue
                            if (prev[ny * w + nx]) {
                                nearPrev = true
                                break
                            }
                        }
                        if (nearPrev) break
                    }
                    out[idx] = if (nearPrev) Color.BLACK else NEW_COLOR
                }
            }
        }
        return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).apply {
            setPixels(out, 0, w, 0, 0, w, h)
        }
    }

    private fun countInkPixels(bmp: Bitmap): Int {
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return px.count { isDarkPixel(it, threshold = 180) }
    }

    private fun isDarkPixel(argb: Int, threshold: Int): Boolean {
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        val lum = (299 * r + 587 * g + 114 * b) / 1000
        return lum < threshold
    }

    private fun resolveUrl(base: String, href: String): String = URL(URL(base), href).toString()

    private fun politeGetText(url: String): String {
        val bytes = politeGetBytes(url)
        val text = bytes.toString(Charsets.UTF_8)
        val head = text.take(2000).lowercase()
        if ("just a moment" in head || "turnstile" in head || "captcha" in head) {
            throw IllegalStateException("Anti-bot / CAPTCHA gate detected; stopping cleanly.")
        }
        return text
    }

    private fun politeGetBytes(url: String): ByteArray {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            instanceFollowRedirects = true
            connectTimeout = 12_000
            readTimeout = 20_000
            setRequestProperty("User-Agent", USER_AGENT)
        }
        val code = conn.responseCode
        if (code == 429) {
            conn.disconnect()
            throw IllegalStateException("Rate limited (HTTP 429). Please try again later.")
        }
        if (code in setOf(401, 403)) {
            conn.disconnect()
            throw IllegalStateException("Access denied (HTTP $code).")
        }
        if (code !in 200..299) {
            conn.disconnect()
            throw IllegalStateException("HTTP error $code.")
        }
        return conn.inputStream.use { it.readBytes() }.also { conn.disconnect() }
    }
}
