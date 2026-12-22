package app.marmalade.stt.recognizer

import android.app.Activity
import android.app.ActivityOptions
import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.os.Bundle
import android.speech.RecognizerIntent
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.data.SpeechPrefs
import app.marmalade.stt.install.SttEngineCatalog
import app.marmalade.stt.speech.PcmFormat
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/** What the speech-input sheet returns, and the request it runs (#90). */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class RecognizerResultsTest {

    @Test
    fun `results carry the hypotheses and an unavailable confidence for each`() {
        val intent = recognizerResults(arrayListOf("Hello there.", "hello there"))
        assertEquals(listOf("Hello there.", "hello there"), intent.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS))
        assertArrayEquals(floatArrayOf(-1f, -1f), intent.getFloatArrayExtra(RecognizerIntent.EXTRA_CONFIDENCE_SCORES), 0f)
    }

    @Test
    fun `the pending intent's fill-in keeps the caller's bundle`() {
        val callerBundle = Bundle().apply { putString("query_id", "42") }
        val fillIn = recognizerResults(arrayListOf("Hi."), callerBundle)
        assertEquals("42", fillIn.getStringExtra("query_id"))
        assertEquals(listOf("Hi."), fillIn.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS))
        assertArrayEquals(floatArrayOf(-1f), fillIn.getFloatArrayExtra(RecognizerIntent.EXTRA_CONFIDENCE_SCORES), 0f)
    }

    /** Without it Android 14+ blocks the caller's result activity when the caller has none on screen, as a widget. */
    @Test
    fun `a result by pending intent may open the caller's activity from the visible sheet (289)`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pending = PendingIntent.getActivity(app, 0, Intent(app, Activity::class.java), PendingIntent.FLAG_MUTABLE)

        sendResults(app, pending, recognizerResults(arrayListOf("Hi.")))

        val start = shadowOf(app).nextStartedActivityForResult
        assertEquals(listOf("Hi."), start.intent.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS))
        val options = ReflectionHelpers.callConstructor(
            ActivityOptions::class.java, ReflectionHelpers.ClassParameter.from(Bundle::class.java, start.options ?: Bundle()),
        )
        assertEquals(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_IF_VISIBLE, options.pendingIntentBackgroundActivityStartMode)
    }

    @Test
    fun `the results follow max results and formatting`() {
        val formatting = RecognitionRequest(formatting = true)
        assertEquals(listOf("Hi.", "hi"), recognizerResults(formatting.hypotheses("Hi.", "hi")).getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS))
        val one = formatting.copy(maxResults = 1)
        assertEquals(listOf("Hi."), recognizerResults(one.hypotheses("Hi.", "hi")).getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS))
    }

    @Test
    fun `the sheet runs a plain one-shot, keeping the caller's pause`() {
        val segmented = RecognitionRequest(
            completeSilenceMs = 2000,
            minimumLengthMs = 3000,
            segmented = RecognitionRequest.Segmented.COMPLETE_SILENCE,
            audioSource = PcmFormat(),
        ).forSheet()
        assertNull(segmented.segmented)
        assertNull(segmented.audioSource)
        assertEquals(OneShotEnd.FirstEnd, segmented.end())
        assertEquals(2f, segmented.enginePauseSeconds())
        assertEquals(3000L, segmented.minimumLengthMs)
    }

    @Test
    fun `no request language and no other engine keep the stored cleanup`() {
        val prefs = SpeechPrefs(recognitionLanguage = "de")
        val cleanup = RecognitionRequest().cleanup(prefs, engine = null)
        assertEquals(prefs.activeEngine, cleanup.engine)
        assertEquals(prefs.cleanupLanguage(), cleanup.language)
    }

    @Test
    fun `a routed request is cleaned as its engine, in the caller's language`() {
        val prefs = SpeechPrefs(selectedEngineId = SttEngineCatalog.PARAKEET_ULTRA)
        val qwen = SttEngineCatalog.byId(SttEngineCatalog.QWEN3)!!
        assertEquals(RecognitionRequest.RequestCleanup(qwen, "ko", personal = true), RecognitionRequest(language = "ko-KR").cleanup(prefs, qwen))
        // An English-only engine writes English whatever the caller asked.
        val p110 = SttEngineCatalog.byId("parakeet-tdt-110m-en")!!
        assertEquals("en", RecognitionRequest(language = "de-DE").cleanup(prefs, p110).language)
    }

    @Test
    fun `the user's snippets and dictionary are only for the mic`() {
        // #139: a caller's own audio needs no mic permission, so it could read the snippets out.
        assertTrue(RecognitionRequest().cleanup(SpeechPrefs(), engine = null).personal)
        assertFalse(RecognitionRequest(audioSource = PcmFormat()).cleanup(SpeechPrefs(), engine = null).personal)
        // The sheet is always the mic.
        assertTrue(RecognitionRequest(audioSource = PcmFormat()).forSheet().cleanup(SpeechPrefs(), engine = null).personal)
    }

    @Test
    fun `a request keeps the words of the user's other languages, unless the caller named one`() {
        // #319: English first, German second; Ultra hears both.
        val prefs = SpeechPrefs(selectedEngineId = SttEngineCatalog.PARAKEET_ULTRA, autoLanguages = listOf("en-US", "de-DE"))
        assertEquals(setOf("de"), RecognitionRequest().cleanup(prefs, engine = null).otherLanguages)
        assertEquals(emptySet<String>(), RecognitionRequest(language = "en-US").cleanup(prefs, engine = null).otherLanguages)
    }
}
