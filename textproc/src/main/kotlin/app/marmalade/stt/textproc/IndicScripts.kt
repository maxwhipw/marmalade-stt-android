package app.marmalade.stt.textproc

import java.text.Normalizer

/**
 * Text in a neighbouring Indic script, moved into the script of the language spoken (#184).
 *
 * The nine main Indic scripts (Devanagari, Bengali, Gurmukhi, Gujarati, Oriya, Tamil, Telugu,
 * Kannada, Malayalam) sit in parallel Unicode blocks of 128 code points, U+0900 to U+0D7F, laid
 * out after the same Indian standard (ISCII): the same letter or sign has the same offset in
 * each block (Devanagari क U+0915, Gujarati ક U+0A95, Kannada ಕ U+0C95). A model that takes no
 * language (Omnilingual ASR) sometimes writes the right words in a neighbour's script: a quarter
 * of SVQ's Gujarati recordings came out in Devanagari, a few Telugu ones in Kannada and the other
 * way round. Moving the letters to their own block's offsets recovers them: on Omnilingual's SVQ
 * texts, CER 34.1 → 14.0 in Gujarati, 22.7 → 16.2 in Telugu, 18.6 → 14.8 in Kannada; FLEURS
 * unchanged or better in all eight languages it runs in (`docs/benchmarks/2026-11-omnilingual-engine.md`).
 *
 * A run of one foreign block's characters (a word, or the part of one in that script) moves only
 * as a whole, and only when every character in it has a counterpart in the target block: half a
 * syllable moved would leave one script's consonant with another's vowel signs (Tamil lacks most
 * aspirates, so Devanagari खाना stays as it is on Tamil). Joiners (ZWNJ, ZWJ) inside a word stay
 * in its run. Only the offsets the scripts share move: the signs, vowels, consonants, vowel signs,
 * virama, om and digits ([FOLDING]). The rest hold each script's own letters and signs (Bengali's
 * khanda ta, Telugu's tsa, Malayalam's chillus and fractions, the nukta letters, currency), and so
 * does 0x3C in Malayalam, its circular virama where the others have the nukta. The dandas (। ॥,
 * U+0964/U+0965), which every Indic script uses, stay as they are inside a run that moves.
 * Assamese writes ra and wa with letters of its own (ৰ U+09F0, ৱ U+09F1), so those two go there.
 * A moved letter can land on a precomposed or composition-excluded code point (Devanagari श into
 * Gurmukhi is U+0A36, which NFC writes as ਸ + ਼), so a changed text is put back into NFC. "Has a
 * counterpart" also follows the device's Unicode tables, so a letter added to Unicode recently may
 * stay put on an older phone. Text in other scripts (Latin, Arabic for Urdu or Sindhi) is untouched.
 */
object IndicScripts {

    private const val FIRST = 0x0900
    private const val END = 0x0D80
    private const val BLOCK = 0x80
    private const val MALAYALAM = 0x0D00
    private const val NUKTA = 0x3C
    private const val ZWNJ = '\u200C'
    private const val ZWJ = '\u200D'
    private val DANDAS = setOf(0x64, 0x65)

    /**
     * Offsets that are the same sign in every block that has them: candrabindu to visarga,
     * vowels and consonants, nukta, avagraha to virama, om, the vocalic vowels and digits.
     */
    private val FOLDING = ((0x01..0x03) + (0x05..0x39) + NUKTA + (0x3D..0x4D) + 0x50 + (0x60..0x63) + (0x66..0x6F)).toSet()

    /** The block each Indic language is written in, by ISO 639-1 code. */
    private val BLOCKS = mapOf(
        "hi" to 0x0900, "mr" to 0x0900, "ne" to 0x0900, "sa" to 0x0900,
        "bn" to 0x0980, "as" to 0x0980,
        "pa" to 0x0A00,
        "gu" to 0x0A80,
        "or" to 0x0B00,
        "ta" to 0x0B80,
        "te" to 0x0C00,
        "kn" to 0x0C80,
        "ml" to 0x0D00,
    )

    /** Assamese's own ra and wa, by the offset of the shared letter. */
    private val ASSAMESE = mapOf(0x30 to 0x09F0, 0x35 to 0x09F1)

    /** [text] with every run of another Indic block in [languageCode]'s, where it fits whole; [text] itself for other languages. */
    fun toScriptOf(text: String, languageCode: String): String {
        val target = BLOCKS[languageCode] ?: return text
        if (text.none { blockOf(it.code).let { b -> b != null && b != target } }) return text
        val out = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val block = blockOf(text[i].code)
            if (block == null || block == target) {
                out.append(text[i++])
                continue
            }
            var end = i
            while (end < text.length && (blockOf(text[end].code) == block || text[end] == ZWNJ || text[end] == ZWJ)) end++
            val moved = (i until end).map { j -> text[j].let { if (it == ZWNJ || it == ZWJ) it.code else counterpart(it.code, block, target, languageCode) } }
            if (moved.all { it != null }) moved.forEach { out.append(it!!.toChar()) } else out.append(text, i, end)
            i = end
        }
        val folded = out.toString()
        return if (folded == text) text else Normalizer.normalize(folded, Normalizer.Form.NFC)
    }

    private fun blockOf(cp: Int): Int? = if (cp in FIRST until END) cp - (cp - FIRST) % BLOCK else null

    /** [cp], from the [block] starting there, as a character of the [target] block, or null where it has none. */
    private fun counterpart(cp: Int, block: Int, target: Int, languageCode: String): Int? {
        val offset = cp - block
        if (offset in DANDAS) return cp
        if (offset !in FOLDING || (offset == NUKTA && (block == MALAYALAM || target == MALAYALAM))) return null
        if (languageCode == "as") ASSAMESE[offset]?.let { return it }
        return (target + offset).takeIf { Character.isDefined(it) }
    }
}
