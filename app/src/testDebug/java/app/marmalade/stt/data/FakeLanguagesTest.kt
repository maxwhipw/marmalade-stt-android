package app.marmalade.stt.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** The debug builds' `debug.marmalade.languages` property, for screenshots (#103). */
class FakeLanguagesTest {

    @Test
    fun `each part, in any order, with spaces and empty parts`() {
        assertEquals(
            LanguageSignals(app = listOf("fr"), system = listOf("en-US", "ja-JP"), keyboards = listOf("en-US", "iw_IL")),
            FakeLanguages.parse("app=fr;system=en-US,ja-JP;keyboards=en-US,iw_IL"),
        )
        assertEquals(
            LanguageSignals(system = listOf("de-DE", "en-US")),
            FakeLanguages.parse("keyboards=; system = de-DE , en-US"),
        )
    }
}
