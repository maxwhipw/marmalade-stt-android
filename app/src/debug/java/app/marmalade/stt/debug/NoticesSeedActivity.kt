package app.marmalade.stt.debug

import androidx.activity.ComponentActivity
import android.os.Bundle
import android.util.Log
import app.marmalade.stt.notices.NoticeSettings
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.runBlocking

/**
 * Debug-only: puts the notices check (#190) in a known state for captures and
 * emulator checks, with no network, then finishes. `--es seed`:
 *  - `optin`: nothing chosen yet (the opt-in card shows);
 *  - `info`, `important`, `link`: notices on, a sample file with that notice
 *    stored, and the day's attempt marked spent, so no fetch replaces it;
 *  - `off`: notices off.
 * `adb shell am start -n app.marmalade.stt.debug/app.marmalade.stt.debug.NoticesSeedActivity --es seed info`
 * The sample texts are made up for the captures, not notices.
 */
@AndroidEntryPoint
class NoticesSeedActivity : ComponentActivity() {

    @Inject lateinit var settings: NoticeSettings

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val seed = intent.getStringExtra("seed")
        runBlocking {
            settings.reset()
            when (seed) {
                "optin", null -> Unit
                "off" -> settings.setEnabled(false)
                else -> {
                    // The day's attempt first: a live screen that sees notices on must find no check due.
                    settings.setLastCheck(System.currentTimeMillis())
                    settings.setFile(sample(seed))
                    settings.setEnabled(true)
                }
            }
        }
        Log.i(TAG, "seeded $seed")
        finish()
    }

    private fun sample(kind: String): String {
        val level = if (kind == "important") "important" else "info"
        val link = if (kind == "link") {
            """, "link": {"label": {"en": "Read more"}, "url": "https://github.com/maxwhipw/marmalade-stt-android"}"""
        } else {
            ""
        }
        return """{"format": 1, "notices": [{"id": "sample-$kind", "level": "$level",
            "title": {"en": "Sample notice"},
            "body": {"en": "This is a made-up notice that shows how a real one would look. Real notices are short, plain text, and rare."}$link}]}"""
    }

    private companion object {
        const val TAG = "NoticesSeed"
    }
}
