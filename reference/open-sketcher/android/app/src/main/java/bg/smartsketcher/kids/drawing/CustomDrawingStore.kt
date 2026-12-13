package bg.smartsketcher.kids.drawing

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Persistent local storage for dynamically added drawing sets (voice/AI generated,
 * pushed over LAN HTTP endpoint, imported from URL, or gallery photos).
 *
 * Stored under <appFiles>/custom_drawings/<id>/ (excluded from cloud backup).
 */
class CustomDrawingStore(context: Context) {
    private val rootDir = File(context.filesDir, "custom_drawings").apply { mkdirs() }

    data class StoredMeta(
        val id: String,
        val titleBg: String,
        val titleEn: String,
        val categoryBg: String,
        val stepCount: Int,
        val createdAt: Long,
        val source: String,
    )

    fun listStoredMeta(): List<StoredMeta> {
        val dirs = rootDir.listFiles { f -> f.isDirectory } ?: return emptyList()
        return dirs.mapNotNull { dir ->
            runCatching {
                val m = JSONObject(File(dir, "manifest.json").readText(Charsets.UTF_8))
                val tBg = m.optString("title", dir.name)
                StoredMeta(
                    id = dir.name,
                    titleBg = tBg,
                    titleEn = m.optString("title_en", tBg).ifBlank { tBg },
                    categoryBg = m.optString("category", "✨ Мои рисунки"),
                    stepCount = m.getJSONArray("steps").length(),
                    createdAt = m.optLong("createdAt", dir.lastModified()),
                    source = m.optString("source", "custom"),
                )
            }.getOrNull()
        }.sortedByDescending { it.createdAt }
    }

    fun listCatalogItems(): List<CatalogItem> = listStoredMeta().map { m ->
        CatalogItem(
            id = m.id,
            titleBg = m.titleBg,
            titleEn = m.titleEn,
            categoryBg = "✨ Мои рисунки",
            categoryEn = "✨ My Drawings",
            kind = CatalogItem.Kind.CUSTOM_LOCAL,
            customDirId = m.id,
        )
    }

    fun loadThumbnail(id: String): Bitmap? {
        val dir = File(rootDir, sanitizeId(id))
        val manifestFile = File(dir, "manifest.json")
        if (!manifestFile.exists()) return null
        val steps = JSONObject(manifestFile.readText(Charsets.UTF_8)).getJSONArray("steps")
        if (steps.length() == 0) return null
        val lastFile = File(dir, steps.getJSONObject(steps.length() - 1).getString("file"))
        return if (lastFile.exists()) BitmapFactory.decodeFile(lastFile.absolutePath) else null
    }

    fun loadActivity(id: String): DrawingActivity? {
        val dir = File(rootDir, sanitizeId(id))
        val manifestFile = File(dir, "manifest.json")
        if (!manifestFile.exists()) return null
        val m = JSONObject(manifestFile.readText(Charsets.UTF_8))
        val stepsArr = m.getJSONArray("steps")
        val steps = ArrayList<RenderedStep>(stepsArr.length())
        for (i in 0 until stepsArr.length()) {
            val s = stepsArr.getJSONObject(i)
            val f = File(dir, s.getString("file"))
            val bmp = BitmapFactory.decodeFile(f.absolutePath) ?: continue
            val instrBg = s.optString("instruction", "Стъпка ${i + 1}")
            val instrEn = s.optString("instruction_en", instrBg).ifBlank { instrBg }
            steps.add(RenderedStep(i + 1, instrBg, bmp, instructionEn = instrEn))
        }
        if (steps.isEmpty()) return null
        val colorGuideFile = File(dir, "color_guide.png")
        val colorGuideBmp = if (colorGuideFile.exists()) BitmapFactory.decodeFile(colorGuideFile.absolutePath) else null
        val sourceSvgFile = File(dir, "source.svg")
        val sourceSvg = if (sourceSvgFile.exists()) sourceSvgFile.readText(Charsets.UTF_8) else null
        val sourceJsonFile = File(dir, "source_vector.json")
        val sourceVectorJson = if (sourceJsonFile.exists()) sourceJsonFile.readText(Charsets.UTF_8) else null

        val tBg = m.optString("title", id)
        return DrawingActivity(
            id = id,
            titleBg = tBg,
            titleEn = m.optString("title_en", tBg).ifBlank { tBg },
            steps = steps,
            source = m.optString("source", "custom"),
            colorGuideBitmap = colorGuideBmp,
            sourceSvg = sourceSvg,
            sourceVectorJson = sourceVectorJson,
        )
    }

    fun saveDrawingActivity(
        activity: DrawingActivity,
        categoryBg: String = "✨ Мои рисунки",
    ): StoredMeta {
        val safeId = sanitizeId(activity.id.ifBlank { "custom_${System.currentTimeMillis()}" })
        val dir = File(rootDir, safeId).apply { mkdirs() }
        val stepsJson = JSONArray()
        for ((idx, step) in activity.steps.withIndex()) {
            val fname = "step-${(idx + 1).toString().padStart(2, '0')}.png"
            FileOutputStream(File(dir, fname)).use { out ->
                step.bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
            stepsJson.put(
                JSONObject()
                    .put("step", idx + 1)
                    .put("file", fname)
                    .put("instruction", step.instructionBg)
                    .put("instruction_en", step.instructionEn)
            )
        }
        activity.colorGuideBitmap?.let { guide ->
            FileOutputStream(File(dir, "color_guide.png")).use { out ->
                guide.compress(Bitmap.CompressFormat.PNG, 100, out)
            }
        }
        activity.sourceSvg?.let { svg ->
            File(dir, "source.svg").writeText(svg, Charsets.UTF_8)
        }
        activity.sourceVectorJson?.let { vecJson ->
            File(dir, "source_vector.json").writeText(vecJson, Charsets.UTF_8)
        }
        val now = System.currentTimeMillis()
        val manifest = JSONObject()
            .put("id", safeId)
            .put("title", activity.titleBg)
            .put("title_en", activity.titleEn)
            .put("category", categoryBg)
            .put("source", activity.source)
            .put("createdAt", now)
            .put("steps", stepsJson)
        File(dir, "manifest.json").writeText(manifest.toString(2), Charsets.UTF_8)
        return StoredMeta(safeId, activity.titleBg, activity.titleEn, categoryBg, activity.steps.size, now, activity.source)
    }

    fun saveFromVectorJson(jsonText: String, categoryBg: String = "✨ Мои рисунки"): StoredMeta {
        val id = "vec_${System.currentTimeMillis()}"
        val activity = VectorStepRenderer.renderFromJson(id, jsonText, highlightNew = true, source = "endpoint-vector")
        return saveDrawingActivity(activity, categoryBg = categoryBg)
    }

    fun saveFromSvg(titleBg: String, svgText: String, categoryBg: String = "✨ Мои рисунки"): StoredMeta {
        val id = "svg_${System.currentTimeMillis()}"
        val activity = PastelkiSvgRenderer.renderActivityFromSvg(id, titleBg, svgText, highlightNew = true, source = "endpoint-svg")
        return saveDrawingActivity(activity, categoryBg = categoryBg)
    }

    fun saveFromBase64StepsPayload(payloadJson: String): StoredMeta {
        val obj = JSONObject(payloadJson)
        val title = obj.optString("title", "Нова рисунка").ifBlank { "Нова рисунка" }
        val category = obj.optString("category", "✨ Мои рисунки").ifBlank { "✨ Мои рисунки" }
        val stepsArr = obj.getJSONArray("steps")
        require(stepsArr.length() in 1..20) { "Expected 1..20 steps" }

        val rendered = ArrayList<RenderedStep>(stepsArr.length())
        for (i in 0 until stepsArr.length()) {
            val s = stepsArr.getJSONObject(i)
            val instr = s.optString("instruction", "Стъпка ${i + 1}")
            val b64 = s.getString("pngBase64").substringAfter("base64,")
            val bytes = Base64.decode(b64, Base64.DEFAULT)
            val rawBmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                ?: throw IllegalArgumentException("Invalid PNG at step ${i + 1}")
            val fitted = if (rawBmp.width == 160 && rawBmp.height == 128) {
                rawBmp
            } else {
                Bitmap.createScaledBitmap(rawBmp, 160, 128, true).also { rawBmp.recycle() }
            }
            rendered.add(RenderedStep(i + 1, instr, fitted))
        }
        val activity = DrawingActivity(
            id = "pack_${System.currentTimeMillis()}",
            titleBg = title,
            steps = rendered,
            source = "endpoint-steps",
        )
        return saveDrawingActivity(activity, categoryBg = category)
    }

    fun delete(id: String): Boolean {
        val dir = File(rootDir, sanitizeId(id))
        return dir.exists() && dir.deleteRecursively()
    }

    private fun sanitizeId(raw: String): String =
        raw.replace(Regex("[^a-zA-Z0-9_-]"), "_").take(64).ifBlank { "drawing_${System.currentTimeMillis()}" }
}
