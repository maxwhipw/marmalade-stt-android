package app.marmalade.stt.ui.onboarding

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The setup guide names other apps' settings by their labels, so these must
 * match what the user sees (#11: FUTO Keyboard 0.1.30 and Android's keyboard
 * list, checked on the emulator; #244: FUTO 0.1.30 again, on a Pixel 6a).
 */
class OnboardingCopyTest {

    private val strings: String =
        File("src/main/res/values/strings.xml").readText() + File("src/main/res/values/strings_onboarding_keyboards.xml").readText()

    private fun string(name: String): String =
        Regex("""<string name="$name">(.*?)</string>""").find(strings)?.groupValues?.get(1)
            ?: error("no string $name")

    @Test
    fun `the FUTO steps use FUTO 0_1_30's labels`() {
        // Checked on a Pixel 6a with FUTO Keyboard 0.1.30, the latest release (#244 round 7).
        assertTrue(string("onboarding_kb_step_futo_open"), "Voice Input" in string("onboarding_kb_step_futo_open"))
        assertTrue(string("onboarding_kb_step_futo_switch"), "Disable built-in voice input" in string("onboarding_kb_step_futo_switch"))
    }

    @Test
    fun `the steps name our keyboard as Android lists it`() {
        for (name in listOf("onboarding_kb_step_pick", "onboarding_kb_step_only_voice", "onboarding_kb_step_fossify_method")) {
            assertTrue(string(name), string("ime_name") in string(name))
        }
    }
}
