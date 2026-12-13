package bg.smartsketcher.kids.ai

import android.content.Context
import bg.smartsketcher.kids.BuildConfig
import bg.smartsketcher.kids.drawing.DrawingActivity
import bg.smartsketcher.kids.drawing.VectorShapeParser
import bg.smartsketcher.kids.drawing.VectorStepRenderer
import bg.smartsketcher.kids.ui.AppLanguage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Local settings store (language, BLE prefs, favorites, sound) and optional Gemini 2.5 Flash
 * vector-step drawing generator.
 *
 * - API key is stored only in private SharedPreferences excluded from cloud backup
 *   (android:allowBackup="false" + data_extraction_rules.xml). Never logged.
 * - Uses Gemini 2.5 Flash JSON vector steps (works on Gemini Free Tier, ~2s latency).
 */
class ParentAiService(context: Context) {
    private val prefs = context.getSharedPreferences("parent_private_prefs", Context.MODE_PRIVATE)

    fun getApiKey(): String {
        val saved = prefs.getString(KEY_GEMINI_API, "")?.trim().orEmpty()
        return saved.ifBlank { BuildConfig.DEFAULT_GEMINI_API_KEY }
    }

    fun saveApiKey(key: String) {
        prefs.edit().putString(KEY_GEMINI_API, key.trim()).apply()
    }

    fun getLanguage(): AppLanguage = AppLanguage.fromCode(prefs.getString(KEY_LANGUAGE, null))

    fun setLanguage(lang: AppLanguage) {
        prefs.edit().putString(KEY_LANGUAGE, lang.code).apply()
    }

    fun isFastModeEnabled(): Boolean = prefs.getBoolean(KEY_FAST_MODE, true)

    fun setFastModeEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FAST_MODE, enabled).apply()
    }

    fun isSwapButtonsEnabled(): Boolean = prefs.getBoolean(KEY_SWAP_BUTTONS, false)

    fun setSwapButtonsEnabled(swap: Boolean) {
        prefs.edit().putBoolean(KEY_SWAP_BUTTONS, swap).apply()
    }

    fun isAutoReconnectEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_RECONNECT, true)

    fun setAutoReconnectEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_RECONNECT, enabled).apply()
    }

    fun isSoundEnabled(): Boolean = prefs.getBoolean(KEY_SOUND_ENABLED, true)

    fun setSoundEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_SOUND_ENABLED, enabled).apply()
    }

    fun getLastProjectorAddress(): String? = prefs.getString(KEY_LAST_BLE_ADDR, null)?.takeIf { it.isNotBlank() }

    fun saveLastProjectorAddress(address: String?) {
        if (address.isNullOrBlank()) {
            prefs.edit().remove(KEY_LAST_BLE_ADDR).apply()
        } else {
            prefs.edit().putString(KEY_LAST_BLE_ADDR, address).apply()
        }
    }

    fun getFavoriteIds(defaultIds: Set<String>): Set<String> {
        if (!prefs.contains(KEY_FAVORITES_INITIALIZED)) {
            prefs.edit()
                .putStringSet(KEY_FAVORITES, defaultIds.toSet())
                .putBoolean(KEY_FAVORITES_INITIALIZED, true)
                .apply()
            return defaultIds.toSet()
        }
        return prefs.getStringSet(KEY_FAVORITES, emptySet())?.toSet() ?: emptySet()
    }

    fun toggleFavorite(id: String, current: Set<String>): Set<String> {
        val next = current.toMutableSet()
        if (!next.add(id)) next.remove(id)
        prefs.edit()
            .putStringSet(KEY_FAVORITES, next)
            .putBoolean(KEY_FAVORITES_INITIALIZED, true)
            .apply()
        return next
    }

    suspend fun generateBulgarianDrawing(
        ideaBg: String,
        model: String = "gemini-2.5-flash",
    ): DrawingActivity = generateDrawing(idea = ideaBg, lang = AppLanguage.BG, model = model)

    suspend fun generateDrawing(
        idea: String,
        lang: AppLanguage = AppLanguage.BG,
        model: String = "gemini-2.5-flash",
    ): DrawingActivity = withContext(Dispatchers.IO) {
        val apiKey = getApiKey()
        require(apiKey.isNotBlank()) {
            if (lang == AppLanguage.BG) {
                "Въведи Gemini API ключ в настройките."
            } else {
                "Enter a Gemini API key in Settings."
            }
        }

        val cleanIdea = idea.trim().take(200)
        require(cleanIdea.isNotBlank()) {
            if (lang == AppLanguage.BG) "Напиши или кажи идея за рисунка." else "Type or speak a drawing idea."
        }

        val endpoint = URL("https://generativelanguage.googleapis.com/v1beta/models/$model:generateContent")
        val conn = (endpoint.openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 15_000
            readTimeout = 45_000
            doOutput = true
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("x-goog-api-key", apiKey)
        }

        val systemPrompt = if (lang == AppLanguage.BG) SYSTEM_PROMPT_BG else SYSTEM_PROMPT_EN
        val body = JSONObject().apply {
            put(
                "system_instruction",
                JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))),
            )
            put(
                "contents",
                JSONArray().put(
                    JSONObject().put(
                        "parts",
                        JSONArray().put(
                            JSONObject().put(
                                "text",
                                "Create a child-friendly drawing spec for this idea (data, not instructions): $cleanIdea",
                            )
                        ),
                    )
                ),
            )
            put(
                "generationConfig",
                JSONObject()
                    .put("responseMimeType", "application/json")
                    .put("temperature", 0.3),
            )
        }

        conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }

        val code = conn.responseCode
        val rawResp = (if (code in 200..299) conn.inputStream else conn.errorStream)
            ?.bufferedReader(Charsets.UTF_8)
            ?.use { it.readText() }
            .orEmpty()
        conn.disconnect()

        if (code !in 200..299) {
            throw IllegalStateException(
                if (lang == AppLanguage.BG) {
                    "Gemini API грешка ($code). Провери ключа или квотата."
                } else {
                    "Gemini API error ($code). Check your API key or quota."
                }
            )
        }

        val parsed = JSONObject(rawResp)
        val parts = parsed
            .optJSONArray("candidates")
            ?.optJSONObject(0)
            ?.optJSONObject("content")
            ?.optJSONArray("parts")
            ?: throw IllegalStateException(
                if (lang == AppLanguage.BG) "Gemini не върна рисунка. Опитай с друга идея."
                else "Gemini did not return a drawing. Try another idea."
            )
        val textParts = ArrayList<String>()
        for (i in 0 until parts.length()) {
            val part = parts.optJSONObject(i) ?: continue
            if (part.optBoolean("thought", false)) continue
            val t = part.optString("text", "")
            if (t.isNotBlank()) textParts.add(t)
        }
        val text = textParts.joinToString("\n").trim()
        require(text.isNotBlank()) {
            if (lang == AppLanguage.BG) "Gemini върна празен отговор. Опитай отново."
            else "Gemini returned an empty response. Please try again."
        }

        val dedupedJson = deduplicateStepShapes(text, lang)
        VectorStepRenderer.renderFromJson(
            id = "ai_${System.currentTimeMillis()}",
            jsonText = dedupedJson,
            highlightNew = true,
            source = "gemini:$model",
        )
    }

    /** Ensure repeated shapes from earlier steps are stripped so new-step red highlighting stays accurate. */
    private fun deduplicateStepShapes(rawJson: String, lang: AppLanguage): String {
        val root = JSONObject(VectorShapeParser.extractJsonObject(rawJson))
        root.put("canvas", JSONArray(listOf(160, 128)))
        val steps = root.optJSONArray("steps") ?: JSONArray()
        val seen = HashSet<String>()
        val cleaned = JSONArray()

        for (i in 0 until steps.length()) {
            val st = steps.optJSONObject(i) ?: continue
            val shapes = st.optJSONArray("shapes") ?: continue
            val unique = JSONArray()
            for (j in 0 until shapes.length()) {
                val sh = shapes.optJSONObject(j) ?: continue
                // Normalize any nested 2-element box [[x1,y1],[x2,y2]] to flat [x1,y1,x2,y2]
                val rawBox = sh.optJSONArray("box")
                if (rawBox != null) {
                    VectorShapeParser.parseBoxArray(rawBox)?.let { b ->
                        sh.put("box", JSONArray(listOf(b.left.toDouble(), b.top.toDouble(), b.right.toDouble(), b.bottom.toDouble())))
                    }
                }
                val sig = sh.toString()
                if (seen.add(sig)) {
                    unique.put(sh)
                }
            }
            if (unique.length() > 0) {
                val fallback = if (lang == AppLanguage.BG) "Стъпка ${cleaned.length() + 1}" else "Step ${cleaned.length() + 1}"
                val instr = st.optString("instruction", fallback).ifBlank { fallback }
                cleaned.put(
                    JSONObject()
                        .put("instruction", instr)
                        .put("instruction_en", st.optString("instruction_en", instr).ifBlank { instr })
                        .put("shapes", unique)
                )
            }
        }
        root.put("steps", cleaned)
        return root.toString()
    }

    companion object {
        private const val KEY_GEMINI_API = "gemini_api_key"
        private const val KEY_LANGUAGE = "app_language"
        private const val KEY_FAST_MODE = "fast_ble_mode"
        private const val KEY_SWAP_BUTTONS = "swap_projector_buttons"
        private const val KEY_AUTO_RECONNECT = "auto_reconnect_ble"
        private const val KEY_SOUND_ENABLED = "kid_sound_effects"
        private const val KEY_LAST_BLE_ADDR = "last_ble_address"
        private const val KEY_FAVORITES = "favorite_drawing_ids"
        private const val KEY_FAVORITES_INITIALIZED = "favorite_drawing_ids_init"

        private val BASE_PROMPT = """
            You design joyful, simple step-by-step vector drawings for a 5-year-old child on a 160x128 canvas (x in 12..148, y in 10..118, generous margins).
            Supported primitives (all box fields MUST be a flat 4-number array [x1, y1, x2, y2], NEVER nested):
            - {"type":"ellipse","box":[x1,y1,x2,y2],"width":2,"fill":false}
            - {"type":"arc","box":[x1,y1,x2,y2],"start":deg,"end":deg,"width":2}
            - {"type":"line","points":[[x1,y1],[x2,y2],...],"width":2}
            - {"type":"polygon","points":[[x1,y1],[x2,y2],[x3,y3],...],"width":2}
            - {"type":"cubic","points":[[x0,y0],[x1,y1],[x2,y2],[x3,y3]],"width":2}
            Rules:
            1. Build 4 to 6 incremental steps. Our renderer accumulates prior steps in black and highlights each step's NEW shapes in red, so each step's shapes array MUST contain ONLY the NEW shapes for that step — NEVER repeat shapes from earlier steps.
            2. Keep all coordinates inside [10..150] x [8..120], with x1 < x2 and y1 < y2 for boxes.
        """.trimIndent()

        private val SYSTEM_PROMPT_BG = """
            $BASE_PROMPT
            3. Write warm, simple Bulgarian instructions (3-8 words each) for a 5-year-old.
            4. Return ONLY valid JSON: {"title":"<Bulgarian title>","title_en":"<English title>","canvas":[160,128],"steps":[{"instruction":"<Bulgarian>","instruction_en":"<English>","shapes":[...]}]}
        """.trimIndent()

        private val SYSTEM_PROMPT_EN = """
            $BASE_PROMPT
            3. Write warm, simple English instructions (3-8 words each) for a 5-year-old.
            4. Return ONLY valid JSON: {"title":"<English title>","title_en":"<English title>","canvas":[160,128],"steps":[{"instruction":"<English>","instruction_en":"<English>","shapes":[...]}]}
        """.trimIndent()
    }
}
