package bg.smartsketcher.kids.drawing

import kotlin.random.Random

/**
 * Pure-Kotlin random drawing picker for the "Surprise Me!" spin wheel.
 * Prefers the active category pool (when >= 2 items), falls back to the full catalog,
 * and avoids picking the exact same drawing twice in a row.
 */
object SurprisePicker {
    fun <T> pickNext(
        categoryPool: List<T>,
        allPool: List<T>,
        lastPickedId: String?,
        idOf: (T) -> String,
        random: Random = Random.Default,
    ): T? {
        val primary = if (categoryPool.size >= 2) categoryPool else allPool
        if (primary.isEmpty()) return null
        if (primary.size == 1) return primary.first()

        val filtered = if (lastPickedId != null) {
            primary.filter { idOf(it) != lastPickedId }
        } else {
            primary
        }
        val pool = if (filtered.isNotEmpty()) filtered else primary
        return pool[random.nextInt(pool.size)]
    }
}
