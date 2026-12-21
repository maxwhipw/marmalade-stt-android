package app.marmalade.stt.install

import app.marmalade.stt.install.DocumentStore.Companion.READ
import app.marmalade.stt.install.DocumentStore.Companion.WRITE
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** [GrantHolds] (#211): shared holds, only our own modes released, leftovers swept at startup. */
class GrantHoldsTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val grants = Grants()
    private val record get() = File(temp.root, "grants")

    @Test
    fun twoTransfersOnOneFolderShareItsGrant() {
        val holds = GrantHolds(grants, record)

        val import = holds.hold(FOLDER, write = false)
        val export = holds.hold(FOLDER, write = true)
        assertEquals(mapOf(FOLDER to (READ or WRITE)), grants.persisted)

        import.close()
        assertEquals(mapOf(FOLDER to (READ or WRITE)), grants.persisted)
        export.close()
        assertEquals(emptyMap<String, Int>(), grants.persisted)
        import.close() // a second close does nothing
        assertEquals(listOf(FOLDER to (READ or WRITE)), grants.released)
        assertFalse(record.exists())
    }

    @Test
    fun aGrantTheAppAlreadyHeldKeepsItsModes() {
        grants.persisted[FOLDER] = READ // another feature's, e.g. a file being transcribed
        val holds = GrantHolds(grants, record)

        holds.hold(FOLDER, write = true).close()

        assertEquals(listOf(FOLDER to WRITE), grants.released)
        assertEquals(mapOf(FOLDER to READ), grants.persisted)
    }

    @Test
    fun aProcessDeathsHoldIsReleasedAtStartupAndNoOtherGrant() {
        GrantHolds(grants, record).hold(FOLDER, write = true) // never closed: the process dies
        grants.persisted[OTHER] = READ
        assertTrue(record.exists())

        GrantHolds(grants, record) // the next process

        assertEquals(mapOf(OTHER to READ), grants.persisted)
        assertEquals(listOf(FOLDER to (READ or WRITE)), grants.released)
        assertFalse(record.exists())
    }

    @Test
    fun aGrantThatCantBePersistedIsNeitherRecordedNorReleased() {
        grants.persistable = false
        val holds = GrantHolds(grants, record)

        val hold = holds.hold(FOLDER, write = false)
        assertFalse(record.exists())
        hold.close()

        assertTrue(grants.released.isEmpty())
    }

    /** Only the grant calls; a transfer's document calls aren't GrantHolds'. */
    private class Grants : DocumentStore {
        val persisted = mutableMapOf<String, Int>()
        val released = mutableListOf<Pair<String, Int>>()
        var persistable = true

        override fun persistedModes(uri: String) = persisted[uri] ?: 0

        override fun persist(uri: String, modes: Int): Boolean {
            if (!persistable) return false
            persisted[uri] = (persisted[uri] ?: 0) or modes
            return true
        }

        override fun release(uri: String, modes: Int) {
            released += uri to modes
            val left = (persisted[uri] ?: 0) and modes.inv()
            if (left == 0) persisted.remove(uri) else persisted[uri] = left
        }

        override fun describe(doc: String) = throw UnsupportedOperationException()
        override fun treeRoot(tree: String) = throw UnsupportedOperationException()
        override fun children(folder: DocumentStore.Entry) = throw UnsupportedOperationException()
        override fun createFolder(parent: DocumentStore.Entry, name: String) = throw UnsupportedOperationException()
        override fun createFile(parent: DocumentStore.Entry, name: String) = throw UnsupportedOperationException()
        override fun delete(doc: DocumentStore.Entry) = throw UnsupportedOperationException()
        override fun openInput(doc: String) = throw UnsupportedOperationException()
        override fun openOutput(doc: DocumentStore.Entry) = throw UnsupportedOperationException()
    }

    private companion object {
        const val FOLDER = "content://provider/tree/picked"
        const val OTHER = "content://provider/document/talk.m4a"
    }
}
