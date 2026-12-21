package app.marmalade.stt.ui.onboarding

import app.marmalade.stt.data.LanguageChoice
import app.marmalade.stt.install.EngineLanguages
import app.marmalade.stt.install.SttEngineDescriptor

// The model step's languages (#244, Max 2026-12-19 and 2026-12-20, rulings
// 20, 21 and 23, card R and the walkthrough): "Languages you speak", from
// the phone's whole language list and the user's changes (UserLanguageStore),
// so someone whose phone lists their language second never downloads an
// English engine first. Shown as plain text; the engines below are for these
// languages. Change opens the languages screen, the one place they change.
// No Android types: unit-tested (SetupLanguageTest).

object SetupLanguage {

    /** The step's languages: the ticked ones among [rows] ([UserLanguageStore.choices]) an engine is for ([offered]), in order. */
    fun ticked(rows: List<LanguageChoice>, offered: Collection<String>): List<String> {
        val codes = offered.toSet()
        return rows.filter { it.ticked && it.code in codes }.map { it.code }
    }

    /**
     * The card's "Also transcribes: English, French": the user's other
     * [languages] [engine] transcribes besides those it was picked for
     * ([served]), in their order.
     */
    fun alsoWrites(engine: SttEngineDescriptor, languages: List<String>, served: Collection<String>): List<String> =
        languages.filter { it !in served && EngineLanguages.supports(engine, it) }
}
