package app.marmalade.stt.recognizer

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.speech.RecognitionService
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.test.core.app.ApplicationProvider
import app.marmalade.stt.foreignExtra
import app.marmalade.stt.MainActivity
import app.marmalade.stt.ShareAudioActivity
import app.marmalade.stt.sent
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers

/**
 * #300: an app's intent with an extra only that app can read (its own Parcelable) must not take our
 * process down: the voice keyboard runs in it too. Android 9 (`sdk = 28`) reads every extra at the
 * first one asked for; from Android 13 only reading that extra itself throws.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class UnreadableExtrasTest {

    private val app: Application get() = ApplicationProvider.getApplicationContext()

    private fun recognize(vararg foreign: String) = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "en-US")
        for (key in foreign) putExtra(key, foreignExtra())
    }

    // -- the RecognitionService -------------------------------------------------

    /** Sends [intent] to the service, and returns the error codes the caller got. */
    private fun startListening(intent: Intent): List<Int> {
        val errors = mutableListOf<Int>()
        val service = Robolectric.buildService(MarmaladeRecognitionService::class.java).get()
        val listenerClass = Class.forName("android.speech.IRecognitionListener")
        val listener = Proxy.newProxyInstance(listenerClass.classLoader, arrayOf(listenerClass)) { _, method, args ->
            if (method.name == "onError") errors += args[0] as Int
            null
        }
        val constructor = RecognitionService.Callback::class.java.declaredConstructors.first { listenerClass in it.parameterTypes }
        constructor.isAccessible = true
        val callback = constructor.newInstance(
            *constructor.parameterTypes.map { type ->
                when {
                    type == RecognitionService::class.java -> service
                    type == listenerClass -> listener
                    type == Int::class.javaPrimitiveType -> 10_123
                    else -> android.content.AttributionSource.Builder(10_123).build()
                }
            }.toTypedArray(),
        )
        val start = MarmaladeRecognitionService::class.java
            .getDeclaredMethod("onStartListening", Intent::class.java, RecognitionService.Callback::class.java)
        start.isAccessible = true
        try {
            start.invoke(service, intent, callback)
        } catch (e: InvocationTargetException) {
            throw e.targetException
        }
        return errors
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `the service answers an unreadable request with a client error`() {
        assertEquals(listOf(SpeechRecognizer.ERROR_CLIENT), startListening(recognize("com.example.theirs").sent()))
    }

    @Test
    fun `an audio source that can't be read is an audio error`() {
        assertEquals(listOf(SpeechRecognizer.ERROR_AUDIO), startListening(recognize(RecognizerIntent.EXTRA_AUDIO_SOURCE).sent()))
    }

    // -- the speak-now sheet ----------------------------------------------------

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `the sheet closes with a client error`() {
        val controller = Robolectric.buildActivity(RecognizeSpeechActivity::class.java, recognize("com.example.theirs").sent())
        val sheet = controller.get()
        ReflectionHelpers.setField(Class.forName("app.marmalade.stt.recognizer.Hilt_RecognizeSpeechActivity"), sheet, "injected", true)
        controller.create()
        assertTrue(sheet.isFinishing)
        assertEquals(RecognizerIntent.RESULT_CLIENT_ERROR, shadowOf(sheet).resultCode)
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `results go without the caller's own extras when those can't be read`() {
        // A caller's own Parcelable in the bundle meant for its extras: the request itself reads fine.
        val request = recognize()
            .putExtra(RecognizerIntent.EXTRA_RESULTS_PENDINGINTENT_BUNDLE, Bundle().apply { putParcelable("theirs", foreignExtra()) })
            .sent()
        assertEquals("en-US", RecognitionRequest.from(request).language)
        val results = recognizerResults(arrayListOf("Hello."), request.getBundleExtra(RecognizerIntent.EXTRA_RESULTS_PENDINGINTENT_BUNDLE))
        assertEquals(listOf("Hello."), results.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS))
    }

    @Test
    fun `a result PendingIntent that can't be read is none, a real one is kept`() {
        assertNull(resultPendingIntent(recognize(RecognizerIntent.EXTRA_RESULTS_PENDINGINTENT).sent()))
        val pending = PendingIntent.getBroadcast(app, 0, Intent("com.example.RESULT").setPackage("com.example"), PendingIntent.FLAG_IMMUTABLE)
        assertNotNull(resultPendingIntent(recognize().putExtra(RecognizerIntent.EXTRA_RESULTS_PENDINGINTENT, pending)))
    }

    // -- the language-details broadcast -----------------------------------------

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `an unreadable language-details request is answered cancelled`() {
        manifestLanguageDetailsReceiver()
        var answer: Int? = null
        val answered = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                answer = resultCode
            }
        }
        val request = Intent(RecognizerIntent.ACTION_GET_LANGUAGE_DETAILS).putExtra("com.example.theirs", foreignExtra()).sent()
        app.sendOrderedBroadcast(request, null, answered, null, Activity.RESULT_FIRST_USER, null, null)
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(Activity.RESULT_CANCELED, answer)
    }

    // -- a shared file, and MainActivity ----------------------------------------

    private fun share() = Intent(Intent.ACTION_SEND).setType("audio/mp4")

    private fun assertSharesNothing(intent: Intent) {
        val activity = Robolectric.buildActivity(ShareAudioActivity::class.java, intent).create().get()
        assertNull(shadowOf(activity).nextStartedActivity)
        assertTrue(activity.isFinishing)
    }

    @Test
    fun `a shared file that can't be read starts nothing`() {
        assertSharesNothing(share().putExtra(Intent.EXTRA_STREAM, foreignExtra()).sent())
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `a share with an unreadable extra starts nothing on Android 9`() {
        assertSharesNothing(share().putExtra("com.example.theirs", foreignExtra()).sent())
    }

    private fun handOff() = MainActivity.transcribeIntent(app, Uri.parse("content://media/external/audio/media/18"))

    @Test
    fun `MainActivity takes no file from a hand-off it can't read`() {
        // The hand-off's own extra, under a name of ours, with the sender's class in it.
        val key = handOff().extras!!.keySet().single()
        assertNull(MainActivity.transcribeUri(handOff().putExtra(key, foreignExtra()).sent()))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun `MainActivity takes nothing from an intent it can't read on Android 9`() {
        val foreign = MainActivity.openIntent(app).putExtra("com.example.theirs", foreignExtra())
        // From Recents too, where the file isn't wanted: whoever reads the intent next must not crash either.
        for (intent in listOf(Intent(foreign), Intent(foreign).addFlags(Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY))) {
            val sent = intent.sent()
            assertNull(MainActivity.transcribeUri(sent))
            assertEquals(false, sent.getBooleanExtra(MainActivity.EXTRA_OPEN_DICTATE, false))
        }
    }
}

/** The manifest's [LanguageDetailsReceiver], without Hilt: its fields are the test's to set. */
internal fun manifestLanguageDetailsReceiver(): LanguageDetailsReceiver =
    shadowOf(ApplicationProvider.getApplicationContext<Application>()).registeredReceivers
        .map { it.broadcastReceiver }.filterIsInstance<LanguageDetailsReceiver>().single()
        .also { ReflectionHelpers.setField(Class.forName("app.marmalade.stt.recognizer.Hilt_LanguageDetailsReceiver"), it, "injected", true) }
