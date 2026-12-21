package app.marmalade.stt.speech

import org.junit.Assert.assertEquals
import org.junit.Test

/** Canary 1B v2's and Parakeet Ultra's word-final Greek `<unk>` is ς (#112, #105). */
class FinalSigmaTest {

    @Test
    fun `a word-final unk after a Greek letter is a final sigma`() {
        // NVIDIA's HF discussion #26: "ο κύριος Αντώνης" came out without its sigmas.
        assertEquals("ο κύριος Αντώνης", unkAsFinalSigma("ο κύριο<unk> Αντώνη<unk>"))
        assertEquals("Τις πόλεις, και τους δρόμους.", unkAsFinalSigma("Τι<unk> πόλει<unk>, και του<unk> δρόμου<unk>."))
        assertEquals("ως", unkAsFinalSigma("ω<unk>"))
        // Accented and polytonic letters are Greek too.
        assertEquals("ούτως ἀνθρώπους", unkAsFinalSigma("ούτω<unk> ἀνθρώπου<unk>"))
    }

    @Test
    fun `any other unk is left for the cleanup`() {
        // Mid-word: the missing letter isn't a final sigma.
        assertEquals("Α<unk>ρα", unkAsFinalSigma("Α<unk>ρα"))
        // After a capital (the vocabulary lacks some, e.g. Ί), a Latin or Cyrillic letter, or a space.
        assertEquals("ΑΘΗΝΑ<unk>", unkAsFinalSigma("ΑΘΗΝΑ<unk>"))
        assertEquals("word<unk> слово<unk>", unkAsFinalSigma("word<unk> слово<unk>"))
        assertEquals("και <unk> το", unkAsFinalSigma("και <unk> το"))
        assertEquals("", unkAsFinalSigma(""))
        assertEquals("Καλημέρα", unkAsFinalSigma("Καλημέρα"))
    }
}
