package app.marmalade.stt.data

import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** [TestDataStores] (#255): restarts on one file never meet a store still letting go, and every test uses it. */
class TestDataStoresTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    @Test
    fun `a file reopened straight after a write is free and sees the write`() = runBlocking {
        val file = File(tmp.root, "s.preferences_pb")
        val count = intPreferencesKey("count")
        repeat(50) { n ->
            val store = stores.open(file)
            assertEquals(if (n == 0) null else n - 1, store.data.first()[count])
            store.edit { it[count] = n }
        }
    }

    /** A bare `PreferenceDataStoreFactory.create` in a test, with its own scope to cancel, is how #255's flake came about. */
    @Test
    fun `every unit test opens its DataStores through TestDataStores`() {
        val tests = File("src/test/java")
        assertTrue(tests.isDirectory)
        val own = setOf("TestDataStores.kt", "TestDataStoresTest.kt")
        val bypassing = tests.walk()
            .filter { it.isFile && it.extension == "kt" && it.name !in own && "PreferenceDataStoreFactory" in it.readText() }
            .map { it.name }
            .toList()
        assertEquals(emptyList<String>(), bypassing)
    }
}
