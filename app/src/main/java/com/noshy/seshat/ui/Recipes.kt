package com.noshy.seshat.ui

import com.noshy.seshat.core.Levels
import com.noshy.seshat.core.Sat
import com.noshy.seshat.core.Unblend2
import com.noshy.seshat.core.Watermark

/** One slider on the recipe screen. All values are whole numbers so a slider can drive them. */
data class Knob(val id: String, val label: String, val min: Int, val max: Int, val def: Int, val suffix: String = "")

/**
 * A recipe is a whole way of cleaning a page, and it owns its settings. The colour boost is the last
 * step inside the recipe, not a separate question after it.
 */
data class Recipe(val id: String, val name: String, val levels: Boolean, val sat: Boolean,
                  val knobs: List<Knob>, val note: String = "")

/** One rendered page held in memory while the user drags: the costly parts are computed once. */
class Prep(val w: Int, val h: Int, val px: IntArray) {
    private var bg: Array<IntArray>? = null
    private var pts: Levels.Points? = null

    fun background(): Array<IntArray> {
        val have = bg
        if (have != null) return have
        val made = Unblend2.background(px, w, h)
        bg = made
        return made
    }

    fun points(): Levels.Points {
        val have = pts
        if (have != null) return have
        val made = Levels.measure(px)
        pts = made
        return made
    }
}

const val LONG_SIDE = 1200

object Recipes {

    val power = Knob("power", "قوة الإزالة", 8, 35, 22, "٪")
    val paper = Knob("paper", "نضافة الخلفية", 0, 100, 60, "٪")
    val range = Knob("range", "مدى العلامة", 8, 60, 34)
    val guard = Knob("guard", "حماية النص", 1, 5, 2)
    val white = Knob("white", "قوة التبييض", 0, 2, 1)
    val sat = Knob("sat", "قوة التشبع", 100, 200, 130, "٪")

    /**
     * The two filter names live here and nowhere else: changing a name here changes it everywhere.
     * Final words, set by the user: the second one is "تحسين" because it darkens the ink as well as
     * whitening the paper, so "ورق نضيف" described only half of what it does.
     */
    const val NAME_OURS = "بدون علامة مائية"
    const val NAME_LEVELS = "تحسين"

    /**
     * One short line under each filter, so the user knows the cost before starting. Same rule as the
     * names: the words live here and nowhere else.
     */
    const val NOTE_OURS = "أبطأ: بيفصل العلامة من كل صفحة"
    const val NOTE_LEVELS = "سريع"

    /** Two filters, and nothing to adjust on either of them. */
    val all = listOf(
        Recipe("unblend", NAME_OURS, false, false, emptyList(), NOTE_OURS),
        Recipe("lev", NAME_LEVELS, true, false, emptyList(), NOTE_LEVELS)
    )

    fun by(id: String): Recipe = all.firstOrNull { it.id == id } ?: all[0]

    fun defaults(id: String): Map<String, Int> =
        if (by(id).levels) mapOf("white" to white.def)
        else mapOf("power" to power.def, "paper" to paper.def, "range" to range.def, "guard" to guard.def)

    /** The recipe on one page. The preview and the file run go through this same function. */
    fun run(prep: Prep, r: Recipe, v: Map<String, Int>): IntArray {
        var cur: IntArray = if (r.levels) {
            val t = Levels.tables(prep.points(), v["white"] ?: white.def)
            Levels.apply(prep.px, t[0], t[1], t[2])
        } else {
            // the port of clean_watermark.py, unchanged: same order, same constants
            Watermark.clean(prep.px, prep.w, prep.h).px
        }
        if (r.sat) cur = Sat.apply(cur, (v["sat"] ?: sat.def) / 100f)
        return cur
    }

    /** how much of the page the recipe visibly moved */
    fun changedPct(before: IntArray, after: IntArray): Float {
        var n = 0
        for (i in before.indices) {
            val b = before[i]
            val a = after[i]
            val d = maxOf(
                Math.abs(((b shr 16) and 0xFF) - ((a shr 16) and 0xFF)),
                Math.abs(((b shr 8) and 0xFF) - ((a shr 8) and 0xFF)),
                Math.abs((b and 0xFF) - (a and 0xFF))
            )
            if (d >= 3) n++
        }
        return 100f * n / maxOf(1, before.size)
    }
}

/** The open recipe screen: which recipe, its settings, which page is previewed, and where it applies. */
data class TuneState(
    val docName: String,
    val pages: List<Int>,
    val recipe: String,
    val values: Map<String, Map<String, Int>>,
    val page: Int,
    val allPages: Boolean = true,
    val chosen: Set<Int> = emptySet(),
    val previewPath: String? = null,
    val beforePath: String? = null,
    val showBefore: Boolean = false,
    val thumbs: Map<String, String> = emptyMap(),
    val busy: Boolean = false
) {
    fun knobs(): List<Knob> = Recipes.by(recipe).knobs

    fun value(k: Knob): Int = values[recipe]?.get(k.id) ?: k.def

    fun targets(): List<Int> = if (allPages) pages else chosen.sorted()

    fun withValue(knobId: String, v: Int): TuneState {
        val mine = HashMap<String, Int>(values[recipe] ?: emptyMap())
        mine[knobId] = v
        val all = HashMap<String, Map<String, Int>>(values)
        all[recipe] = mine
        return copy(values = all)
    }

    fun pageLabel(): String = "صفحة ${pages.indexOf(page) + 1} من ${pages.size}"
}
