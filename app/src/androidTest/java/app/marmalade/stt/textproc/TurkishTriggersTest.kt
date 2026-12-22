package app.marmalade.stt.textproc

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

/**
 * TextPipelineTest.turkishTriggers on Android, whose regex engine (ICU) folds the Turkish i's
 * differently from the JVM's (#299): there "ışık" never matched "Işık", nor "imzam" "İmzam".
 */
@RunWith(AndroidJUnit4::class)
class TurkishTriggersTest {
    private fun replaced(from: String, text: String): String {
        val config = TextProcConfig(
            language = "tr", replacements = listOf(Replacement(from, "X")), capitalizeSentences = false,
        )
        return TextPipeline(config).process(text).insert
    }

    @Test
    fun turkishTriggersMatchTheirOwnCapitals() {
        assertEquals("X geldi", replaced("imzam", "İmzam geldi"))
        assertEquals("bu X geldi", replaced("İmzam", "bu imzam geldi"))
        assertEquals("X açık", replaced("ışık", "Işık açık"))
        assertEquals("X güzel", replaced("şarkı", "ŞARKI güzel"))
        assertEquals("X yok", replaced("wifi", "WIFI yok"))
        assertEquals("X yok", replaced("LinkedIn", "linkedin yok"))
        assertEquals("sinir bozucu", replaced("sınır", "sinir bozucu"))
        assertEquals("sınır kapısı", replaced("sinir", "sınır kapısı"))
    }
}
