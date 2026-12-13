package bg.smartsketcher.kids.drawing

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Color themes for the "Magic Coloring Guide" projected onto paper in full RGB565 color.
 * Preserves dark outlines and pure white highlights while transforming fill colors in HSV space.
 */
enum class ColorGuideTheme(
    val id: String,
    val labelBg: String,
    val labelEn: String,
    val swatchArgb: Int,
) {
    ORIGINAL("original", "🎨 Оригинал", "🎨 Original", 0xFFF6C945.toInt()),
    RAINBOW("rainbow", "🌈 Дъга", "🌈 Rainbow", 0xFFE91E63.toInt()),
    PINK_MAGIC("pink", "🩷 Магия", "🩷 Magic Pink", 0xFFF48FB1.toInt()),
    OCEAN("ocean", "💙 Океан", "💙 Ocean", 0xFF29B6F6.toInt()),
    SUNNY("sunny", "💛 Слънце", "💛 Sunny", 0xFFFFB300.toInt()),
    FOREST("forest", "💚 Гора", "💚 Forest", 0xFF66BB6A.toInt()),
}

/**
 * Pure-Kotlin color parser and HSV theme remapper (JVM-unit-testable without Android Color).
 */
object ColorGuideMath {
    /**
     * Parses CSS hex colors (#RGB, #RRGGBB, #AARRGGBB) and common named colors to ARGB Int.
     * Returns null for "none", "transparent", blank, or unrecognized values.
     */
    fun parseSvgColor(raw: String?): Int? {
        val s = raw?.trim()?.lowercase().orEmpty()
        if (s.isEmpty() || s == "none" || s == "transparent") return null
        return when (s) {
            "white" -> 0xFFFFFFFF.toInt()
            "black" -> 0xFF000000.toInt()
            "red" -> 0xFFE53935.toInt()
            "blue" -> 0xFF1E88E5.toInt()
            "green" -> 0xFF43A047.toInt()
            "yellow" -> 0xFFFDD835.toInt()
            "pink" -> 0xFFF48FB1.toInt()
            "orange" -> 0xFFFB8C00.toInt()
            "purple" -> 0xFF8E24AA.toInt()
            else -> {
                if (!s.startsWith("#")) return null
                val hex = s.substring(1)
                when (hex.length) {
                    3 -> {
                        val r = hex[0].digitToIntOrNull(16) ?: return null
                        val g = hex[1].digitToIntOrNull(16) ?: return null
                        val b = hex[2].digitToIntOrNull(16) ?: return null
                        (0xFF shl 24) or ((r * 17) shl 16) or ((g * 17) shl 8) or (b * 17)
                    }
                    6 -> {
                        val rgb = hex.toIntOrNull(16) ?: return null
                        (0xFF shl 24) or rgb
                    }
                    8 -> {
                        val argb = hex.toLongOrNull(16) ?: return null
                        argb.toInt()
                    }
                    else -> null
                }
            }
        }
    }

    /** Applies an opacity multiplier (0..1) to an ARGB color. */
    fun withOpacity(argb: Int, opacity: Float): Int {
        val baseA = (argb ushr 24) and 0xFF
        val outA = (baseA * opacity.coerceIn(0f, 1f)).roundToInt().coerceIn(0, 255)
        return (outA shl 24) or (argb and 0x00FFFFFF)
    }

    /**
     * Transforms an ARGB color according to [theme] while keeping dark outlines and near-white
     * eye glints / paper highlights crisp and untouched.
     */
    fun applyTheme(argb: Int, theme: ColorGuideTheme): Int {
        val a = (argb ushr 24) and 0xFF
        val r = ((argb ushr 16) and 0xFF) / 255f
        val g = ((argb ushr 8) and 0xFF) / 255f
        val b = (argb and 0xFF) / 255f

        val (h, s, v) = rgbToHsv(r, g, b)

        // Preserve pure/near-white highlights (eye glints, paper white) and dark outlines (#4B4453, #3A3A44)
        val isNearWhite = v >= 0.94f && s <= 0.08f
        val isDarkOutline = v <= 0.38f && s <= 0.28f
        if (isNearWhite || isDarkOutline) {
            return argb
        }

        val (newH, newS, newV) = when (theme) {
            ColorGuideTheme.ORIGINAL -> {
                // Slight vibrancy boost so pastel shades look vivid through the RGB565 projector LED
                Triple(h, (s * 1.16f).coerceIn(0f, 1f), v)
            }
            ColorGuideTheme.RAINBOW -> {
                Triple((h + 52f) % 360f, (s * 1.28f).coerceIn(0.35f, 1f), v.coerceIn(0.45f, 0.98f))
            }
            ColorGuideTheme.PINK_MAGIC -> {
                // Map chromatic hues into a joyful pink / lavender / magenta / soft-peach range (295°..355°)
                val mappedH = (295f + (h / 360f) * 65f) % 360f
                Triple(mappedH, (s * 1.15f).coerceIn(0.30f, 0.92f), max(v, 0.72f).coerceAtMost(0.98f))
            }
            ColorGuideTheme.OCEAN -> {
                // Map chromatic hues into turquoise / sky-blue / aqua / periwinkle (175°..235°)
                val mappedH = 175f + (h / 360f) * 60f
                Triple(mappedH, (s * 1.18f).coerceIn(0.32f, 0.95f), max(v, 0.68f).coerceAtMost(0.97f))
            }
            ColorGuideTheme.SUNNY -> {
                // Map chromatic hues into warm coral / golden yellow / tangerine (15°..62°)
                val mappedH = 15f + (h / 360f) * 47f
                Triple(mappedH, (s * 1.20f).coerceIn(0.38f, 0.96f), max(v, 0.75f).coerceAtMost(0.99f))
            }
            ColorGuideTheme.FOREST -> {
                // Map chromatic hues into mint / spring green / emerald / soft teal (92°..162°)
                val mappedH = 92f + (h / 360f) * 70f
                Triple(mappedH, (s * 1.15f).coerceIn(0.32f, 0.92f), max(v, 0.65f).coerceAtMost(0.96f))
            }
        }

        val (nr, ng, nb) = hsvToRgb(newH, newS, newV)
        val ri = (nr * 255f).roundToInt().coerceIn(0, 255)
        val gi = (ng * 255f).roundToInt().coerceIn(0, 255)
        val bi = (nb * 255f).roundToInt().coerceIn(0, 255)
        return (a shl 24) or (ri shl 16) or (gi shl 8) or bi
    }

    /** Cheerful deterministic pastel fill palette for vector JSON drawings without explicit fill colors. */
    val VECTOR_PASTEL_PALETTE: IntArray = intArrayOf(
        0xFFF4A3B4.toInt(), // soft pink
        0xFFF6C945.toInt(), // sunny yellow
        0xFF8EC3F0.toInt(), // sky blue
        0xFF7FD18E.toInt(), // mint green
        0xFFC39BE8.toInt(), // lavender
        0xFFF7B27A.toInt(), // warm peach
    )

    internal fun rgbToHsv(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
        val cMax = max(r, max(g, b))
        val cMin = min(r, min(g, b))
        val delta = cMax - cMin
        val h = when {
            delta < 1e-5f -> 0f
            cMax == r -> 60f * (((g - b) / delta) % 6f)
            cMax == g -> 60f * (((b - r) / delta) + 2f)
            else -> 60f * (((r - g) / delta) + 4f)
        }.let { if (it < 0f) it + 360f else it }
        val s = if (cMax < 1e-5f) 0f else delta / cMax
        return Triple(h, s, cMax)
    }

    internal fun hsvToRgb(h: Float, s: Float, v: Float): Triple<Float, Float, Float> {
        val hh = ((h % 360f) + 360f) % 360f
        val c = v * s
        val x = c * (1f - abs((hh / 60f) % 2f - 1f))
        val m = v - c
        val (rp, gp, bp) = when {
            hh < 60f -> Triple(c, x, 0f)
            hh < 120f -> Triple(x, c, 0f)
            hh < 180f -> Triple(0f, c, x)
            hh < 240f -> Triple(0f, x, c)
            hh < 300f -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        return Triple(rp + m, gp + m, bp + m)
    }
}
