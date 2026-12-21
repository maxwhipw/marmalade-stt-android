package app.marmalade.stt.textproc

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * [IndicScripts] (#184): Omnilingual ASR's own texts in a neighbour's script (SVQ recordings,
 * `docs/benchmarks/2026-11-omnilingual-engine.md`), moved into the spoken language's. Misheard
 * words stay as it wrote them.
 */
class IndicScriptsTest {

    @Test fun `Devanagari and mixed words become Gujarati`() {
        assertEquals("સર્વ પ્રતમ મહભારત કૌણી લખી હતી", IndicScripts.toScriptOf("सर्व प्रतम महभारत कौणी लखी हती", "gu"))
        assertEquals("અમૃત્સર જિલ્લો ક્યા આવેલો છે", IndicScripts.toScriptOf("अमृत्सर जिल्लो क્યा आवેलो છे", "gu"))
        assertEquals("તે લોખુ ફિલ્મ અખીલનાન દેશક કોણ છે", IndicScripts.toScriptOf("તે લोખુ फिल્म अखીलनાन दેशક कોણ છે", "gu"))
    }

    @Test fun `Kannada becomes Telugu and Telugu Kannada`() {
        assertEquals("కాపర్ సల్ఫేట్ యొక్కద్రవి భవన స్థానమ ఎంత", IndicScripts.toScriptOf("ಕಾಪರ್ ಸಲ್ಫೇಟ್ ಯೊಕ್ಕದ್ರವಿ ಭವನ ಸ್ಥಾನಮ ಎಂತ", "te"))
        assertEquals("కేతే పల్లి గ్రామ విస్తీర్ణం యంత", IndicScripts.toScriptOf("ಕೇತే ಪಲ್ಲಿ గ್ರಾమ ವಿಸ್తీర్ణం ಯಂತ", "te"))
        assertEquals("ಚಟ್ಟಂ ಚಿತ್ರದ ಮುಖ್ಯ ನಟ ಯಾರು", IndicScripts.toScriptOf("చట్టం చిత్రద ముఖ్య నట యారు", "kn"))
    }

    @Test fun `the dandas stay, and letters the target lacks`() {
        assertEquals("નમસ્તે।", IndicScripts.toScriptOf("नमस्ते।", "gu"))
        // Tamil has no kha or ga: they stay Devanagari rather than become unassigned code points.
        assertEquals("खग", IndicScripts.toScriptOf("खग", "ta"))
    }

    @Test fun `a run moves whole or not at all`() {
        // Tamil has no kha: the whole word stays, not "खாநா" (a Devanagari consonant with Tamil vowel signs).
        assertEquals("खाना கடை", IndicScripts.toScriptOf("खाना கடை", "ta"))
        // Gurmukhi has no vocalic r sign; the next word, which fits, still moves.
        assertEquals("कृष्ण ਨਮਸਤੇ", IndicScripts.toScriptOf("कृष्ण नमसते", "pa"))
    }

    @Test fun `each script's own signs never move`() {
        // Gurmukhi's tippi (U+0A70) and addak (U+0A71) are at offsets other blocks use for their own signs.
        assertEquals("ਪੰਜਾਬ", IndicScripts.toScriptOf("ਪੰਜਾਬ", "gu"))
        assertEquals("ਪੱਕਾ", IndicScripts.toScriptOf("ਪੱਕਾ", "gu"))
        // Malayalam's 0x3C is its circular virama, not a nukta.
        assertEquals("ज़", IndicScripts.toScriptOf("ज़", "ml"))
        assertEquals("ಜ", IndicScripts.toScriptOf("ज", "kn"))
    }

    @Test fun `offsets that are different letters in different scripts never move (#184 head review)`() {
        // Telugu tsa (U+0C58) would become Devanagari qa; Bengali khanda ta (U+09CE) a vowel sign;
        // Kannada's U+0CDE a Malayalam fraction sign. Each word stays whole.
        assertEquals("ౘా", IndicScripts.toScriptOf("ౘా", "ne"))
        assertEquals("বৎসর", IndicScripts.toScriptOf("বৎসর", "ne"))
        assertEquals("ಹೞೆ", IndicScripts.toScriptOf("ಹೞೆ", "ml"))
        // Malayalam's 0x3C is its circular virama, so it moves neither into nor out of Malayalam.
        assertEquals("ക഼", IndicScripts.toScriptOf("ക഼", "kn"))
        assertEquals("క఼", IndicScripts.toScriptOf("ಕ಼", "te"))
    }

    @Test fun `a moved text is NFC`() {
        // Devanagari sha lands on Gurmukhi U+0A36, which NFC writes as sa + nukta.
        assertEquals("\u0A38\u0A3C\u0A39\u0A30", IndicScripts.toScriptOf("शहर", "pa"))
        // Gurmukhi na + nukta lands on Devanagari na + nukta, which NFC composes to U+0929.
        assertEquals("\u0929", IndicScripts.toScriptOf("\u0A28\u0A3C", "ne"))
    }

    @Test fun `joiners stay inside the word's run`() {
        assertEquals("खा\u200Cना", IndicScripts.toScriptOf("खा\u200Cना", "ta"))
        assertEquals("ખા\u200Cના", IndicScripts.toScriptOf("खा\u200Cना", "gu"))
    }

    @Test fun `Assamese ra and wa are its own letters`() {
        assertEquals("ৰৱি", IndicScripts.toScriptOf("रवि", "as"))
        assertEquals("রাম", IndicScripts.toScriptOf("राम", "bn"))
        // Bengali has no letter at va's place (it writes ব), so this word stays.
        assertEquals("रवि", IndicScripts.toScriptOf("रवि", "bn"))
    }

    @Test fun `other scripts and languages are untouched`() {
        assertEquals("ok नमस्ते", IndicScripts.toScriptOf("ok नमस्ते", "hi"))
        assertEquals("یہ اردو ہے", IndicScripts.toScriptOf("یہ اردو ہے", "gu"))
        assertEquals("नमस्ते", IndicScripts.toScriptOf("नमस्ते", "ur"))
        assertEquals("नमस्ते", IndicScripts.toScriptOf("नमस्ते", "en"))
        assertEquals("", IndicScripts.toScriptOf("", "gu"))
    }

    @Test fun `the pipeline folds only with the engine's flag, Finals and partials`() {
        val on = TextPipeline(TextProcConfig(language = "gu", foldIndicScripts = true))
        val off = TextPipeline(TextProcConfig(language = "gu"))
        assertEquals("સર્વ પ્રતમ મહભારત", on.process("सर्व प्रतम महभारत").insert)
        assertEquals("સર્વ પ્રતમ", on.cleanPartial("सर्व प्रतम"))
        assertEquals("सर्व प्रतम महभारत", off.process("सर्व प्रतम महभारत").insert)
        // The language decides the script: on a Hindi setting Gujarati text becomes Devanagari.
        val hindi = TextPipeline(TextProcConfig(language = "hi-IN", foldIndicScripts = true))
        assertEquals("सर्व", hindi.process("સર્વ").insert)
        // Punjabi is offered: the pipeline's text stays NFC after the fold, Finals and partials.
        val punjabi = TextPipeline(TextProcConfig(language = "pa", foldIndicScripts = true))
        assertEquals("\u0A38\u0A3C\u0A39\u0A30", punjabi.process("शहर").insert)
        assertEquals("\u0A38\u0A3C\u0A39\u0A30", punjabi.cleanPartial("शहर"))
    }
}
