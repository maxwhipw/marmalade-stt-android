package app.marmalade.stt.ui.screen

import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import app.marmalade.stt.R
import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.EngineQuality
import app.marmalade.stt.install.LanguageOptions
import app.marmalade.stt.install.PublishedScores
import app.marmalade.stt.install.QualityRating
import app.marmalade.stt.install.SpeedTier
import app.marmalade.stt.install.SttEngineDescriptor
import app.marmalade.stt.ui.theme.isDark
import java.text.Collator
import java.util.Locale

// -----------------------------------------------------------------------------
// The engine meters (#227, Max's D5, 2026-12-20): bars only, no level words.
// Speed once per engine, accuracy once per language the user speaks.
//
//   SPEED     ◄── SpeechPrefs.speedTier(engine) (SpeedBudget.speedTier at this
//                 phone's budget and threads): SpeedTier.meterFill of 5 bars.
//                 Null (never measured, or the settings not read yet): five
//                 empty bars and "?".
//   ACCURACY  ◄── per language of ratingLanguages(prefs) (the user's languages
//                 on Auto, #244; else the Recognition language), in the order
//                 given: engineAccuracy(engine, code) = EngineQuality.stars
//                 from SCORES in THAT language (else a published figure,
//                 PublishedScores, #227 Q2), never another one's.
//                 Untested there: five empty bars and "?" (UNTESTED_SHOWN).
//                 Not offered there: no line at all; the card's language note
//                 says "Doesn't transcribe X" (languageNote, missingLanguages).
//
//   EngineMeters  the one composable every engine surface draws (the Engines
//                 tab's card and row, the details dialog, the setup guide).
//                 It holds the layout choice: D5a, the labelled grid (MeterGrid).
//                 A switch to D5b (a chip per meter, see the lab
//                 docs/design/engine-rating-lab.html) replaces its body only.
//
// D5a: "Speed" on one line, "Accuracy" beside the first language, a line per
// language under it; the bars in one column at the end, so they compare
// straight down the list. Where that doesn't fit (narrow rows, large fonts:
// MeterLayout), "Accuracy" goes on its own line above the languages, and
// failing that each bar goes under its name.
//
// One calm colour (onSurfaceVariant), lit bars filled and unlit ones
// outlined, so "3 of 5" reads by shape as well as shade. No traffic light,
// and never the brand orange. TalkBack: each line is one description
// ("Speed on this phone: 3 of 5", "Accuracy in Greek: not tested yet"),
// merged into the card's one stop.
// -----------------------------------------------------------------------------

/**
 * Whether a language the engine is offered for but nobody measured it in
 * gets a line (five empty bars and "?", "not tested yet"): the lab's Q2
 * default (head, 2026-12-20). False leaves the language out of the meters.
 */
const val UNTESTED_SHOWN = true

/** How many bars a meter has: the five speed tiers and the five star levels. */
const val METER_BARS = 5

/** An engine's accuracy in one language: rated in [stars] of [METER_BARS], or [Untested]. */
sealed interface Accuracy {
    data class Rated(val stars: Int) : Accuracy

    data object Untested : Accuracy
}

/**
 * [engine]'s accuracy in [code] (a normalised code): its stars there from
 * [EngineQuality.SCORES] ([EngineQuality.stars], the near-best floor
 * included), else from a published figure ([PublishedScores], #227 Q2),
 * [Accuracy.Untested] where it is offered but neither has it, and null where
 * it isn't offered. Never another language's rating.
 */
fun engineAccuracy(engine: SttEngineDescriptor, code: String): Accuracy? {
    if (!EngineLanguages.supports(engine, code)) return null
    val measured = EngineQuality.error(engine.id, code)
    val stars = measured?.let { EngineQuality.stars(code, it) }
        ?: PublishedScores.stars(engine.id, code)
        ?: return Accuracy.Untested
    val error = measured ?: PublishedScores.ROWS[engine.id]?.get(code)?.error
    return Accuracy.Rated(error?.let { meterCap(stars, it) } ?: stars)
}

/**
 * The bars for a truly bad error rate (#227 Q4, Max 2026-12-20 9:03 PM): the
 * near-best floor keeps the best engine for a language at 3 bars or more,
 * unless its error rate (WER, or CER where the language counts characters) is
 * over [CAP_TWO_ABOVE] %, which caps it at 2 bars, or over [CAP_ONE_ABOVE] %,
 * at 1, the best engine too. Only the meters: the recommender and the
 * languages list keep [EngineQuality.stars].
 */
fun meterCap(stars: Int, error: Double): Int = when {
    error > CAP_ONE_ABOVE -> minOf(stars, 1)
    error > CAP_TWO_ABOVE -> minOf(stars, 2)
    else -> stars
}

const val CAP_TWO_ABOVE = 15.0
const val CAP_ONE_ABOVE = 20.0

/** The accuracy lines [engine] gets for [languages], in their order ([engineAccuracy], [UNTESTED_SHOWN]). */
fun accuracyLines(engine: SttEngineDescriptor, languages: List<String>): List<Pair<String, Accuracy>> =
    languages.distinct().mapNotNull { code ->
        engineAccuracy(engine, code)?.takeIf { UNTESTED_SHOWN || it is Accuracy.Rated }?.let { code to it }
    }

/** The speed meter's TalkBack text: "Speed on this phone: 3 of 5", or "… not measured yet". */
@Composable
fun speedDescription(tier: SpeedTier?): String =
    if (tier == null) {
        stringResource(R.string.a11y_engine_speed_unmeasured)
    } else {
        stringResource(R.string.a11y_engine_speed_of, tier.meterFill, METER_BARS)
    }

/** An accuracy line's TalkBack text: "Accuracy in Greek: 3 of 5", or "… not tested yet". */
@Composable
fun accuracyDescription(code: String, accuracy: Accuracy): String {
    val name = languageNameInText(code)
    return when (accuracy) {
        is Accuracy.Rated -> stringResource(R.string.a11y_engine_accuracy_of, name, accuracy.stars, METER_BARS)
        Accuracy.Untested -> stringResource(R.string.a11y_engine_accuracy_untested, name)
    }
}

/**
 * [engine]'s meters: speed on this phone ([speedTier], null when not
 * measured) and accuracy in each of [languages] (normalised codes, main
 * first: [ratingLanguages] on the Engines tab, the setup's languages there).
 * The layout choice lives here alone (D5a, [MeterGrid]).
 */
@Composable
fun EngineMeters(
    engine: SttEngineDescriptor,
    speedTier: SpeedTier?,
    languages: List<String>,
    modifier: Modifier = Modifier,
) {
    MeterGrid(speedTier = speedTier, accuracy = accuracyLines(engine, languages), modifier = modifier)
}

/** How [MeterGrid] lays its lines out at the width it has. */
enum class MeterLayout {
    /** D5a as drawn: key, language, bars on one line. */
    GRID,

    /** "Accuracy" on its own line; each language and its bars on one line under it. */
    KEY_ABOVE,

    /** Each name on its own line, its bars under it. */
    STACKED,
}

/**
 * The layout that fits [available] px: [MeterLayout.GRID] when the widest
 * key ([keyWidth]) and the widest language name ([nameWidth]) fit beside the
 * [bars] with [gap] between each, else [MeterLayout.KEY_ABOVE] when the
 * name and the bars do, else [MeterLayout.STACKED]. All in px.
 */
fun meterLayout(available: Int, keyWidth: Int, nameWidth: Int, bars: Int, gap: Int): MeterLayout = when {
    keyWidth + gap + nameWidth + gap + bars <= available -> MeterLayout.GRID
    nameWidth + gap + bars <= available -> MeterLayout.KEY_ABOVE
    else -> MeterLayout.STACKED
}

/** D5a, the labelled grid. */
@Composable
private fun MeterGrid(speedTier: SpeedTier?, accuracy: List<Pair<String, Accuracy>>, modifier: Modifier = Modifier) {
    val keyStyle = MaterialTheme.typography.labelMedium
    val nameStyle = keyStyle.copy(fontWeight = FontWeight.SemiBold)
    val speedKey = stringResource(R.string.engine_detail_speed)
    val accuracyKey = stringResource(R.string.engine_meter_accuracy)
    val names = accuracy.map { (code, _) -> languageName(code) }
    val unknown = speedTier == null || accuracy.any { it.second == Accuracy.Untested }
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    fun width(text: String, style: TextStyle) = measurer.measure(text, style).size.width
    val keyWidth = maxOf(width(speedKey, keyStyle), if (accuracy.isEmpty()) 0 else width(accuracyKey, keyStyle))
    val nameWidth = names.maxOfOrNull { width(it, nameStyle) } ?: 0
    // The "?" sits in a slot after the bars, the same on every line, so the bars still line up.
    val unknownSlot = if (unknown) with(density) { width("?", nameStyle).toDp() + UnknownGap } else 0.dp
    val bars = BarsWidth + unknownSlot
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val gapPx = with(density) { ColumnGap.roundToPx() }
        val layout = meterLayout(constraints.maxWidth, keyWidth, nameWidth, with(density) { bars.roundToPx() }, gapPx)
        val keyColumn = with(density) { keyWidth.toDp() } + ColumnGap
        Column(verticalArrangement = Arrangement.spacedBy(LineGap)) {
            MeterLine(
                key = speedKey,
                name = null,
                fill = speedTier?.meterFill,
                description = speedDescription(speedTier),
                layout = layout,
                keyColumn = keyColumn,
                unknownSlot = unknownSlot,
                keyStyle = keyStyle,
                nameStyle = nameStyle,
            )
            if (layout != MeterLayout.GRID && accuracy.isNotEmpty()) {
                // Its own line: not a TalkBack stop, the lines below say "Accuracy in …".
                Text(
                    text = accuracyKey,
                    style = keyStyle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            accuracy.forEachIndexed { i, (code, value) ->
                MeterLine(
                    key = if (i == 0) accuracyKey else "",
                    name = names[i],
                    fill = (value as? Accuracy.Rated)?.stars,
                    description = accuracyDescription(code, value),
                    layout = layout,
                    keyColumn = keyColumn,
                    unknownSlot = unknownSlot,
                    keyStyle = keyStyle,
                    nameStyle = nameStyle,
                )
            }
        }
    }
}

/**
 * One line of the grid: [key] ("Speed", "Accuracy" or blank) in its column
 * (only in [MeterLayout.GRID]), [name] (a language, or null on the speed
 * line), then the bars. One TalkBack description, [description].
 */
@Composable
private fun MeterLine(
    key: String,
    name: String?,
    fill: Int?,
    description: String,
    layout: MeterLayout,
    keyColumn: Dp,
    unknownSlot: Dp,
    keyStyle: TextStyle,
    nameStyle: TextStyle,
) {
    val dim = MaterialTheme.colorScheme.onSurfaceVariant
    val semantics = Modifier.clearAndSetSemantics { contentDescription = description }
    // The speed line's name is its key: "Speed" in the key's style, where the languages' names go.
    val label = name ?: key
    val labelStyle = if (name == null) keyStyle else nameStyle
    val labelColor = if (name == null) dim else MaterialTheme.colorScheme.onSurface
    if (layout == MeterLayout.STACKED) {
        Column(modifier = semantics.fillMaxWidth()) {
            Text(text = label, style = labelStyle, color = labelColor)
            Meter(fill = fill, unknownSlot = unknownSlot, modifier = Modifier.padding(top = 2.dp))
        }
        return
    }
    Row(modifier = semantics.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (layout == MeterLayout.GRID) {
            Text(
                text = key,
                style = keyStyle,
                color = dim,
                modifier = Modifier.width(keyColumn),
            )
            Text(text = name.orEmpty(), style = nameStyle, modifier = Modifier.weight(1f))
        } else {
            Text(text = label, style = labelStyle, color = labelColor, modifier = Modifier.weight(1f))
        }
        Meter(fill = fill, unknownSlot = unknownSlot, modifier = Modifier.padding(start = ColumnGap))
    }
}

/**
 * Five calm bars: [fill] of them filled, the rest outlined; [fill] null (not
 * measured or not tested) all outlined, then "?" in the [unknownSlot].
 */
@Composable
private fun Meter(fill: Int?, unknownSlot: Dp, modifier: Modifier = Modifier) {
    val lit = meterLitColor()
    val off = meterUnlitColor(MaterialTheme.colorScheme.isDark)
    val shape = RoundedCornerShape(50)
    Row(modifier = modifier, verticalAlignment = Alignment.CenterVertically) {
        Row(horizontalArrangement = Arrangement.spacedBy(BarGap)) {
            repeat(METER_BARS) { i ->
                Box(
                    Modifier
                        .size(width = BarWidth, height = BarHeight)
                        .then(if (fill != null && i < fill) Modifier.background(lit, shape) else Modifier.border(1.dp, off, shape)),
                )
            }
        }
        if (unknownSlot > 0.dp) {
            Box(Modifier.width(unknownSlot), contentAlignment = Alignment.CenterEnd) {
                if (fill == null) {
                    Text(text = "?", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold, color = lit)
                }
            }
        }
    }
}

/** A lit bar: the scheme's onSurfaceVariant, 3:1 on every card in every preset (MeterContrastTest). */
@Composable
fun meterLitColor(): Color = MaterialTheme.colorScheme.onSurfaceVariant

/**
 * An unlit bar's outline: stone 500 light, stone 400 dark, 3:1 on every
 * card (#68). Not the scheme's outline, whose light stone 400 is 2.3:1 on
 * cream (the shared design library's, #87).
 */
internal fun meterUnlitColor(isDark: Boolean): Color = if (isDark) Color(0xFFA8A29E) else Color(0xFF78716C)

/** The red of a warning on an engine ([SlowPill], a row's warning sign): red 500 dark, red 600 light, 3:1 on every card. */
@Composable
fun slowColor(): Color = slowColor(MaterialTheme.colorScheme.isDark)

internal fun slowColor(isDark: Boolean): Color = if (isDark) Color(0xFFEF4444) else Color(0xFFDC2626)

private val BarWidth = 14.dp
private val BarHeight = 6.dp
private val BarGap = 3.dp
private val BarsWidth = BarWidth * METER_BARS + BarGap * (METER_BARS - 1)
private val UnknownGap = 4.dp
private val ColumnGap = 12.dp
private val LineGap = 8.dp

// -----------------------------------------------------------------------------
// Language names and test sources, for the cards, the details dialog and Settings
// -----------------------------------------------------------------------------

/**
 * Where [rating] comes from, for the info dialog: [text] with the test
 * [sets] (when it names two) and then the [language] (null: none).
 */
data class QualitySource(@StringRes val text: Int, val language: String?, val sets: List<String> = emptyList())

fun qualitySource(rating: QualityRating?): QualitySource {
    if (rating == null) return QualitySource(R.string.engine_quality_source_none, null)
    if (rating.language == "en") return QualitySource(R.string.engine_quality_source_english, null)
    val sets = EngineQuality.SCORES[rating.language]?.sets.orEmpty()
    return if (sets.size == 2) {
        QualitySource(R.string.engine_quality_source_two_sets, rating.language, sets)
    } else {
        QualitySource(R.string.engine_quality_source_fleurs, rating.language)
    }
}

/** An engine's languages on its size line: one language's name, or a count. */
sealed interface LanguagesLabel {
    data class One(val code: String) : LanguagesLabel

    data class Many(val count: Int) : LanguagesLabel
}

fun languagesLabel(codes: Set<String>): LanguagesLabel =
    if (codes.size == 1) LanguagesLabel.One(codes.single()) else LanguagesLabel.Many(codes.size)

/**
 * [codes] ordered by their names in [locale], for Settings → Recognition
 * language and the info dialog's per-engine language ([sortedLanguageChoices]).
 * The [Collator] puts "Árabe" before "Vietnamita" and orders kana,
 * Devanagari and Han names, which a case-insensitive code-point compare
 * doesn't (#51).
 */
fun sortedLanguageCodes(codes: Collection<String>, locale: Locale): List<String> =
    codes.sortedWith(compareBy(Collator.getInstance(locale)) { languageName(it, locale) })

/**
 * An engine's language choices ([LanguageOptions.codes]) in picker order:
 * Auto-detect first, then the languages by name in [locale] (#89).
 */
fun sortedLanguageChoices(codes: List<String>, locale: Locale): List<String> {
    val (auto, languages) = codes.partition { it == LanguageOptions.AUTO }
    return auto + sortedLanguageCodes(languages, locale)
}

/** [codes] as names in [locale], in its alphabetical order, for the info dialog. */
fun sortedLanguageNames(codes: Collection<String>, locale: Locale): List<String> =
    codes.map { languageName(it, locale) }.sortedWith(Collator.getInstance(locale))

/** Whether the font is large enough (150 % and up) to stack a card's parts rather than squeeze them (#68). */
@Composable
fun stackSpecs(): Boolean = LocalDensity.current.fontScale >= STACK_FONT_SCALE

private const val STACK_FONT_SCALE = 1.5f
