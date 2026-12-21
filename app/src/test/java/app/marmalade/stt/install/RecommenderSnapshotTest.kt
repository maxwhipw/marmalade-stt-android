package app.marmalade.stt.install

import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.util.Locale

/**
 * The gate on [EngineRecommender.RULES_VERSION] (#143). A phone keeps its
 * stored recommendation, an engine id, until the version changes, so every
 * change to which engine [EngineRecommender.recommend] picks must come with a
 * new version, whether from a new engine, a [EngineRecommender.preference] or
 * rule change, or a row of [EngineQuality.SCORES], [SpeedBudget.REFERENCE] or
 * [SpeedBudget.PREVIOUS_REFERENCE]. The [EngineRecommender.Reason] isn't
 * stored, so a change to it alone needs no new version and isn't recorded.
 *
 * [SNAPSHOT] holds the picked engines over a grid of every language a user engine
 * offers (and one none does), RAM from 1 to 16 GiB in steps of 0.25 GiB and
 * speed factors from [SpeedBudget.MIN_FACTOR] to [SpeedBudget.MAX_FACTOR] in
 * steps of 0.01, with the shipped tables, once on every engine's current
 * files and once with the [SpeedBudget.PREVIOUS_REFERENCE] rows, under the
 * version it was made with. Exact, no tolerance: a gate, not an inspection.
 *
 * When this fails because the picks changed: bump [EngineRecommender.RULES_VERSION]
 * (say why in its KDoc), run the test again, check the diff it prints, then
 * copy [ACTUAL] over [SNAPSHOT] (`cp app/build/recommender-snapshot.txt
 * app/src/test/resources/recommender-snapshot.txt`). The test writes [ACTUAL]
 * only after the bump, so the snapshot can't be refreshed under the old
 * version by accident.
 */
class RecommenderSnapshotTest {

    @Test
    fun `the recommendations are the snapshot's, made under this rules version`() {
        val stored = File(SNAPSHOT).readText()
        val storedVersion = stored.lineSequence().first().removePrefix(VERSION_PREFIX)
        val actual = render()
        val changes = diff(stored, actual)
        if (storedVersion == EngineRecommender.RULES_VERSION) {
            if (changes.isNotEmpty()) {
                fail(
                    "What phones are recommended changed, but RULES_VERSION is still ${EngineRecommender.RULES_VERSION}. " +
                        "Bump it (say why in its KDoc) and run this test again for the new snapshot.\n" + changes,
                )
            }
            return
        }
        File(ACTUAL).apply { parentFile?.mkdirs() }.writeText(actual)
        val note = if (changes.lines().all { it.startsWith(VERSION_PREFIX, startIndex = 2) }) {
            "No recommendation changed: the bump isn't needed (a phone re-recommends at startup for nothing). "
        } else {
            ""
        }
        fail(
            "RULES_VERSION is ${EngineRecommender.RULES_VERSION}, the snapshot was made under $storedVersion. ${note}" +
                "Check the diff, then: cp app/$ACTUAL app/$SNAPSHOT\n" + changes,
        )
    }

    private fun render(): String = buildString {
        appendLine(VERSION_PREFIX + EngineRecommender.RULES_VERSION)
        appendLine("# EngineRecommender.recommend() over language x RAM x speed (RecommenderSnapshotTest, #143).")
        appendLine("# <language> <files> <RAM range, GiB>: <speed factors> <engine>, runs split by |.")
        val previous = SpeedBudget.withPrevious(SpeedBudget.PREVIOUS_REFERENCE.keys)
        val tables = listOf("current" to SpeedBudget.REFERENCE, "previous" to previous)
        for (language in EngineLanguages.userChoices() + UNCOVERED) for ((files, table) in tables) {
            val rows = RAM_QUARTER_GIB.map { quarters ->
                quarters to runs(FACTORS) { factor -> cell(language, quarters * QUARTER_GIB, factor, table) }
            }
            for (run in rows.chunkedBy { it.second }) {
                val ram = range(run.first().first / 4.0, run.last().first / 4.0, "%.2f") + "G"
                appendLine("$language $files $ram: ${run.first().second}")
            }
        }
    }

    private fun cell(language: String, ram: Long, factor: Double, table: Map<String, EngineSpeed>): String =
        EngineRecommender.recommend(language, ram, SpeedBudget.budget(factor), table).engine.id

    /** [values] as runs of equal [label]s: `0.25-0.40 a | 0.41-4.00 b`. */
    private fun runs(values: List<Double>, label: (Double) -> String): String =
        values.map { it to label(it) }.chunkedBy { it.second }
            .joinToString(" | ") { run -> range(run.first().first, run.last().first, "%.2f") + " " + run.first().second }

    private fun range(from: Double, to: Double, format: String): String =
        if (from == to) format.format(Locale.ROOT, from) else format.format(Locale.ROOT, from) + "-" + format.format(Locale.ROOT, to)

    /** Consecutive elements with the same [key], in order. */
    private fun <T, K> List<T>.chunkedBy(key: (T) -> K): List<List<T>> {
        val out = mutableListOf<MutableList<T>>()
        for (item in this) {
            if (out.isNotEmpty() && key(out.last().last()) == key(item)) out.last().add(item) else out.add(mutableListOf(item))
        }
        return out
    }

    /** Lines only in [old] (`- `) and only in [new] (`+ `), the first [MAX_DIFF_LINES] of each. */
    private fun diff(old: String, new: String): String {
        val oldLines = old.lines().filter { it.isNotEmpty() }
        val newLines = new.lines().filter { it.isNotEmpty() }
        val removed = oldLines - newLines.toSet()
        val added = newLines - oldLines.toSet()
        fun section(lines: List<String>, sign: String) =
            lines.take(MAX_DIFF_LINES).map { "$sign $it" } + if (lines.size > MAX_DIFF_LINES) listOf("$sign … ${lines.size - MAX_DIFF_LINES} more") else emptyList()
        return (section(removed, "-") + section(added, "+")).joinToString("\n")
    }

    private companion object {
        /** Relative to the app module, the unit tests' working directory. */
        const val SNAPSHOT = "src/test/resources/recommender-snapshot.txt"
        const val ACTUAL = "build/recommender-snapshot.txt"
        const val VERSION_PREFIX = "RULES_VERSION "
        const val MAX_DIFF_LINES = 40
        const val QUARTER_GIB = 256L * 1024L * 1024L

        /** A language no engine offers: the English fallback. */
        val UNCOVERED = listOf("xx")
        val RAM_QUARTER_GIB = (4..64).toList()
        val FACTORS = (25..400).map { it / 100.0 }
    }
}
