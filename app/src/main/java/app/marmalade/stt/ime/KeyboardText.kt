package app.marmalade.stt.ime

import app.marmalade.stt.speech.SttEvent
import app.marmalade.stt.textproc.TextPipeline

/**
 * The voice keyboard's text, apart from [VoiceInputService] so it can be
 * tested: the session's events into the editor ([ImeTextWriter]), less what
 * the app already took ([TakenWords], #161), and the hand-back to the user's
 * keyboard once the editor has every edit.
 */
class KeyboardText(private val writer: ImeTextWriter) {

    private val taken = TakenWords()

    /** A session starts: nothing of it is taken. */
    fun started() = taken.reset()

    /** The app restarted input on the same field (`onStartInputView` with `restarting`), its selection [selStart]..[selEnd]. */
    fun inputRestarted(selStart: Int, selEnd: Int = selStart) {
        if (writer.inputRestarted(selStart, selEnd)) taken.tookPartial()
    }

    /**
     * The same field came back after a rotation (#306), its selection [selStart]..[selEnd]: the partial
     * it kept goes back under composing. One that comes back empty lost its text in the rotation:
     * nothing was sent, so nothing counts as taken and the Final writes all of it.
     */
    fun inputReattached(selStart: Int, selEnd: Int) {
        writer.inputRestarted(selStart, selEnd)
    }

    /**
     * Writes one session event into the editor. Returns the event as the
     * panel shows it (a partial without the taken words, its light cleanup
     * only: [TextPipeline.cleanPartial]; the editor composes it as the Final
     * would write it, #223) and whether it is a
     * Final that added words ([ImeTextWriter.commitFinal]) or ended an
     * utterance the app took words from: either ends an auto-mode turn
     * ([VoiceIme.autoEnds]).
     */
    fun onEvent(sent: SttEvent, pipeline: TextPipeline): Pair<SttEvent, Boolean> {
        // A web page that cleared its box by script took the partial with no restart (#258). Only
        // before text events: a Level comes about every 100 ms, and the check reads the editor on the
        // main thread while a lost composition waits for the next edit to take it back.
        if ((sent is SttEvent.Partial || sent is SttEvent.Final) && writer.fieldCleared()) taken.tookPartial()
        val tookSome = sent is SttEvent.Final && taken.any
        // The taken words are cut from the raw text, which is what the session rebuilds.
        val raw = taken.strip(sent)
        val event = if (raw is SttEvent.Partial) SttEvent.Partial(pipeline.cleanPartial(raw.text)) else raw
        var addedWords = false
        when (event) {
            is SttEvent.Partial -> writer.showPartial(event.text, pipeline)
            is SttEvent.Final -> addedWords = writer.commitFinal(event.text, event.nearSilent, pipeline, event.silent) || tookSome
            is SttEvent.NoSpeech, is SttEvent.Error -> writer.clearPartial()
            else -> Unit
        }
        return event to addedWords
    }

    /**
     * Hands the user back to their keyboard with [switch] (returns its
     * result), once the editor has applied every edit ([ImeTextWriter.awaitEdits]):
     * the switch can reach the app first, and edits still queued would be
     * dropped (#161).
     */
    fun handBack(switch: () -> Boolean): Boolean {
        writer.awaitEdits()
        return switch()
    }
}
