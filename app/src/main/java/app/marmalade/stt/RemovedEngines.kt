package app.marmalade.stt

import app.marmalade.stt.data.SpeechSettings
import app.marmalade.stt.install.ModelInstaller
import app.marmalade.stt.speech.SpeedCalibrator
import kotlinx.coroutines.Job

/**
 * Cleans up after engines that left the app (#45), at startup: deletes their
 * files ([ModelInstaller.removeUnknownModels]), forgets stored ids of them
 * ([SpeechSettings.forgetUnknownEngines]) and, when the selection or the
 * recommendation was one of them, recommends again
 * ([SpeedCalibrator.recommendAgain], which pins an installed engine that is
 * running rather than switching to one that isn't downloaded). Also
 * recommends again when the stored recommendation was chosen under older
 * rules ([app.marmalade.stt.data.SpeechPrefs.recommendationOutdated], #50).
 * Returns that recommendation's job, or null when none was needed.
 *
 * An engine that leaves for new downloads only stays in the catalog as
 * [app.marmalade.stt.install.SttEngineDescriptor.retired] (#240, Granite
 * Speech: Max's ruling 16, "don't leave existing users high and dry"), so
 * nothing here touches its files or a stored choice of it.
 *
 * First of all it stores which engines run their previous files
 * ([SpeedCalibrator.syncPreviousFiles], #117), so every recommendation here
 * prices them on the files they have: a first launch after an upgrade has
 * outdated rules, and one made on the current files' costs could make an
 * engine run that the corrected one then pins.
 */
internal suspend fun cleanUpRemovedEngines(
    installer: ModelInstaller,
    settings: SpeechSettings,
    calibrator: SpeedCalibrator,
): Job? {
    calibrator.syncPreviousFiles(calibrator.previousFilesNow())
    installer.removeUnknownModels()
    val choiceGone = settings.forgetUnknownEngines()
    val outdated = settings.current().recommendationOutdated
    return if (choiceGone || outdated) calibrator.recommendAgain() else null
}
