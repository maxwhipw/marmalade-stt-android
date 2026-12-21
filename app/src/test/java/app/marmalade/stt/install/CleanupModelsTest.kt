package app.marmalade.stt.install

import app.marmalade.stt.speech.VoiceIsolation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** #192: the voice-cleanup pack's catalog, which the installer trusts as blindly as the engines'. */
class CleanupModelsTest {

    private val ourReleases = "https://github.com/maxwhipw/marmalade-stt-engines/releases/download/"

    @Test
    fun `the pack is DF3, x7 and CAM++, each with its own id, none an engine's`() {
        assertEquals(
            listOf(CleanupModels.NOISE_REDUCTION, CleanupModels.VOICE_ISOLATION, CleanupModels.SPEAKER_CHECK),
            CleanupModels.all.map { it.id },
        )
        val engineIds = (SttEngineCatalog.engines + DebugEngines.engines).map { it.id }.toSet()
        for (m in CleanupModels.all) {
            assertTrue("bad id ${m.id}", m.id.matches(Regex("[a-z0-9][a-z0-9-]*")))
            assertTrue("${m.id} is also an engine's id", m.id !in engineIds)
            assertEquals(m, CleanupModels.byId(m.id))
            assertTrue("never an engine", SttEngineCatalog.byId(m.id) == null)
        }
    }

    @Test
    fun `every file is pinned on one engines-repo tag no engine uses, named as the engines' are`() {
        val engineTags = SttEngineCatalog.engines.flatMap { it.files + it.previousFiles }
            .map { it.url.substringAfter(ourReleases).substringBefore('/') }.toSet()
        assertTrue("${CleanupModels.TAG} is an engine's tag too", CleanupModels.TAG !in engineTags)
        assertTrue(CleanupModels.TAG.matches(Regex("v[0-9]+")))
        for (m in CleanupModels.all) {
            assertTrue(m.files.isNotEmpty())
            assertTrue(m.previousFiles.isEmpty())
            for (f in m.files) {
                val where = "${m.id}/${f.name}"
                assertTrue("$where name", f.name.matches(Regex("[A-Za-z0-9][A-Za-z0-9._-]*\\.onnx")))
                assertTrue("$where sha256", f.sha256.matches(Regex("[0-9a-f]{64}")))
                assertTrue("$where size", f.sizeBytes > 0)
                // D5: our engines repo only, never Hugging Face.
                assertEquals(where, "$ourReleases${CleanupModels.TAG}/${m.id}-${f.name}", f.url)
            }
        }
        assertEquals(70_776_623L, CleanupModels.all.sumOf { it.sizeBytes })
    }

    @Test
    fun `each model has the files its reader looks up`() {
        val df3 = CleanupModels.byId(CleanupModels.NOISE_REDUCTION)!!
        assertEquals(listOf(FileRole.DENOISER), df3.files.map { it.role })
        // VoiceIsolation reads one folder holding exactly these names, enrol graph first (its ids' order).
        val x7 = CleanupModels.byId(CleanupModels.VOICE_ISOLATION)!!
        assertEquals(listOf(FileRole.ISOLATION_ENROL, FileRole.ISOLATION_CHUNK), x7.files.map { it.role })
        assertEquals(listOf(VoiceIsolation.ENROLL_FILE, VoiceIsolation.CHUNK_FILE), x7.files.map { it.name })
        val cam = CleanupModels.byId(CleanupModels.SPEAKER_CHECK)!!
        assertEquals(listOf(FileRole.SPEAKER_EMBEDDING), cam.files.map { it.role })
        // sherpa-onnx's release name, so the re-hosted file is recognisably theirs.
        assertEquals("3dspeaker_speech_campplus_sv_en_voxceleb_16k.onnx", cam.files.single().name)
    }
}
