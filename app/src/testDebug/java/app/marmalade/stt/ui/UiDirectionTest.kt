package app.marmalade.stt.ui

import android.app.Application
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.LayoutDirection
import app.marmalade.stt.R
import app.marmalade.stt.ui.a11y.A11Y_QUALIFIERS
import app.marmalade.stt.ui.a11y.setThemedContent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The UI is laid out in the direction of the language its strings are in
 * (#294): on a phone set to Hebrew, Persian or Urdu, which the app has no
 * translation for, the English strings left to right; Arabic right to left.
 * Dialogs, sheets and menus are windows of their own, so each is checked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = A11Y_QUALIFIERS)
class UiDirectionTest {
    @get:Rule
    val rule = createComposeRule()

    private val directions = mutableMapOf<String, LayoutDirection>()
    private var sentence: TextLayoutResult? = null

    @Composable
    private fun Record(where: String) {
        directions[where] = LocalLayoutDirection.current
    }

    @OptIn(ExperimentalMaterial3Api::class)
    private fun check(expected: LayoutDirection) {
        rule.setThemedContent {
            Record("screen")
            Text(stringResource(R.string.dictate_no_model_body), onTextLayout = { sentence = it })
            Row(Modifier.fillMaxWidth()) {
                Text("first")
                Text("second")
            }
            AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { Record("dialog") })
            DropdownMenu(expanded = true, onDismissRequest = {}) { Record("menu") }
            ModalBottomSheet(onDismissRequest = {}) { Record("sheet") }
        }
        rule.waitForIdle()

        assertEquals(listOf("screen", "dialog", "menu", "sheet").associateWith { expected }, directions.toMap())
        val text = if (expected == LayoutDirection.Rtl) ResolvedTextDirection.Rtl else ResolvedTextDirection.Ltr
        assertEquals("a sentence's own direction, which places its full stop", text, sentence!!.getParagraphDirection(0))
        val first = rule.onNodeWithText("first").fetchSemanticsNode().boundsInRoot.left
        val second = rule.onNodeWithText("second").fetchSemanticsNode().boundsInRoot.left
        assertTrue("a row's order", if (expected == LayoutDirection.Rtl) first > second else first < second)
    }

    @Test
    @Config(qualifiers = "iw-ldrtl-$A11Y_QUALIFIERS")
    fun `Hebrew gets the English UI left to right`() = check(LayoutDirection.Ltr)

    @Test
    @Config(qualifiers = "fa-ldrtl-$A11Y_QUALIFIERS")
    fun `Persian gets the English UI left to right`() = check(LayoutDirection.Ltr)

    @Test
    @Config(qualifiers = "ur-ldrtl-$A11Y_QUALIFIERS")
    fun `Urdu gets the English UI left to right`() = check(LayoutDirection.Ltr)

    @Test
    @Config(qualifiers = "ar-ldrtl-$A11Y_QUALIFIERS")
    fun `Arabic stays right to left`() = check(LayoutDirection.Rtl)

    @Test
    fun `English is left to right`() = check(LayoutDirection.Ltr)
}
