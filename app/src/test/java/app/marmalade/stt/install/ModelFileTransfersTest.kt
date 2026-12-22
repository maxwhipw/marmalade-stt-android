package app.marmalade.stt.install

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [ModelFileTransfers] (#211) over an in-memory [DocumentStore]: what it lists, skips and maps,
 * the export folder it makes and undoes, the download it cancels and gives back, and the
 * grants it holds. The real installer runs underneath, with a synthetic three-file engine.
 */
class ModelFileTransfersTest {

    @get:Rule
    val temp = TemporaryFolder()

    private val encoder = Random(1).nextBytes(300_000)
    private val decoder = Random(2).nextBytes(500_000)
    private val tokens = Random(3).nextBytes(20_000)

    private lateinit var fetcher: FakeFetcher
    private lateinit var installer: TestInstaller
    private lateinit var downloads: ModelDownloads
    private lateinit var store: FakeStore
    private lateinit var transfers: ModelFileTransfers
    private lateinit var engine: SttEngineDescriptor

    @Before
    fun setUp() {
        val filesDir = temp.newFolder("files")
        fetcher = FakeFetcher()
        installer = TestInstaller(ModelFilesDir { filesDir }, fetcher, EngineRelease { })
        engine = engine(ENGINE)
        installer.engines[ENGINE] = engine
        installer.engines[OTHER] = engine(OTHER)
        downloads = ModelDownloads(installer) {}
        store = FakeStore()
        transfers = ModelFileTransfers(store, installer, downloads, GrantHolds(store, File(temp.root, "grants")))
    }

    private fun engine(id: String): SttEngineDescriptor {
        val files = listOf(
            Triple(FileRole.ENCODER, "enc.onnx", encoder),
            Triple(FileRole.DECODER, "dec.onnx", decoder),
            Triple(FileRole.TOKENS, "tokens.txt", tokens),
        ).map { (role, name, bytes) ->
            val url = "https://test/v1/$id-$name"
            fetcher.files[url] = bytes
            ModelFile(role, name, url, sha256(bytes), bytes.size.toLong())
        }
        return SttEngineDescriptor(
            id = id, displayName = "Test $id", description = 0, family = EngineFamily.WHISPER,
            languages = listOf("en"), licenseId = "MIT", licenseKey = "test", files = files,
        )
    }

    /** Wait (5 s at most) until [check] holds. */
    private fun eventually(check: () -> Boolean) {
        val end = System.nanoTime() + 5_000_000_000L
        while (!check()) {
            assertTrue("timed out", System.nanoTime() < end)
            Thread.sleep(10)
        }
    }

    private fun idle(engineId: String = ENGINE) = runBlocking { withTimeout(3_000) { transfers.busy.first { engineId !in it } } }

    /** The outcome of [engineId]'s transfer, waited for. */
    private fun outcome(engineId: String = ENGINE): TransferOutcome = runBlocking {
        withTimeout(10_000) { transfers.outcomes.first { engineId in it } }.getValue(engineId)
            .also { withTimeout(10_000) { transfers.busy.first { engineId !in it } } }
    }

    private fun folderWithTheEngine(): FakeStore.Node = store.folder("picked").apply {
        file("$ENGINE-enc.onnx", encoder)
        file("$ENGINE-dec.onnx", decoder)
        file("$ENGINE-tokens.txt", tokens)
    }

    // -- import --------------------------------------------------------------

    @Test
    fun aFolderImportSkipsSubfoldersAndTheChecksumList() {
        val picked = folderWithTheEngine().apply {
            file(SHA256SUMS, "x  y\n".toByteArray())
            folder("nested").file("$ENGINE-enc.onnx", encoder)
        }

        transfers.importFolder(ENGINE, picked.ref)

        val report = (outcome() as TransferOutcome.Imported).report
        assertTrue(report.installed)
        assertEquals(emptyList<RefusedPick>(), report.refused)
        assertEquals(setOf("$ENGINE-enc.onnx", "$ENGINE-dec.onnx", "$ENGINE-tokens.txt"), store.opened.map { store.nodes.getValue(it).name }.toSet())
        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
    }

    @Test
    fun aFolderThatWontListIsAnErrorNotMissingFiles() {
        val picked = folderWithTheEngine().apply { listingFails = true }

        transfers.importFolder(ENGINE, picked.ref)

        assertEquals(TransferOutcome.ImportFailed(ENGINE, ImportFailure.FOLDER_UNREADABLE), outcome())
    }

    @Test
    fun picksThatCantBeOpenedAreRefusedAndAProviderCrashIsAnError() {
        val gone = store.folder("docs").file("tokens.txt", tokens).apply { openFails = true }

        transfers.importDocuments(ENGINE, listOf(gone.ref))
        assertEquals(listOf(RefusedPick("tokens.txt", ImportRefusal.UNREADABLE)), (outcome() as TransferOutcome.Imported).report.refused)
        transfers.outcomeShown(ENGINE)

        // A provider throwing something no contract allows (here: a bad tree URI) doesn't take the app down.
        store.treeRootThrows = true
        transfers.importFolder(ENGINE, "content://bad")
        assertEquals(TransferOutcome.ImportFailed(ENGINE, ImportFailure.ERROR), outcome())
    }

    @Test
    fun anImportThatTakesNoFileGivesTheDownloadItCancelledBack() {
        val stalled = fetcher.blockAfter(engine.file(FileRole.ENCODER).url, 1_000)
        downloads.start(ENGINE)
        assertTrue(stalled.await(10, TimeUnit.SECONDS))

        transfers.importDocuments(ENGINE, listOf(store.folder("docs").file("photo.jpg", Random(9).nextBytes(1234)).ref))

        assertTrue((outcome() as TransferOutcome.Imported).report.imported.isEmpty())
        // The download starts again, resuming its partial, and finishes.
        runBlocking { withTimeout(10_000) { installer.state(ENGINE).first { it == InstallState.Installed } } }
        val starts = fetcher.requests.filter { it.first == engine.file(FileRole.ENCODER).url }.map { it.second }
        assertEquals(0L, starts.first())
        assertTrue("$starts", starts.size >= 2 && starts.drop(1).all { it == 1_000L })
    }

    @Test
    fun anImportThatTakesAFileLeavesTheDownloadStopped() {
        val stalled = fetcher.blockAfter(engine.file(FileRole.ENCODER).url, 1_000)
        downloads.start(ENGINE)
        assertTrue(stalled.await(10, TimeUnit.SECONDS))

        transfers.importDocuments(ENGINE, listOf(store.folder("docs").file("tokens.txt", tokens).ref))

        assertEquals(listOf("$ENGINE-tokens.txt"), (outcome() as TransferOutcome.Imported).report.imported)
        runBlocking { withTimeout(10_000) { downloads.running.first { it.isEmpty() } } }
        assertEquals(1, fetcher.requests.count { it.first == engine.file(FileRole.ENCODER).url })
    }

    @Test
    fun aCancelledImportPublishesNothingAndFreesTheEngine() {
        val reading = CountDownLatch(1)
        val doc = store.folder("docs").file("slow", decoder).apply { onRead = { reading.countDown(); Thread.sleep(50) } }

        transfers.importDocuments(ENGINE, listOf(doc.ref))
        assertTrue(reading.await(10, TimeUnit.SECONDS))
        transfers.cancel(ENGINE)

        runBlocking { withTimeout(10_000) { transfers.busy.first { ENGINE !in it } } }
        assertTrue(transfers.outcomes.value.isEmpty())
        transfers.importDocuments(ENGINE, listOf(store.folder("more").file("t", tokens).ref))
        assertEquals(listOf("$ENGINE-tokens.txt"), (outcome() as TransferOutcome.Imported).report.imported)
    }

    @Test
    fun aTransferCancelledBeforeItRunsFreesTheEngine() {
        // Every thread busy (as with IO threads stuck in abandoned provider calls): the job waits in the queue.
        val thread = Executors.newSingleThreadExecutor()
        val blocked = CountDownLatch(1)
        thread.execute { blocked.await(10, TimeUnit.SECONDS) }
        transfers.dispatcher = thread.asCoroutineDispatcher()
        try {
            transfers.importDocuments(ENGINE, listOf(store.folder("docs").file("t", tokens).ref))
            assertTrue(ENGINE in transfers.busy.value)
            transfers.cancel(ENGINE)
            blocked.countDown()

            idle()
            assertTrue(transfers.outcomes.value.isEmpty())
            assertEquals(emptyMap<String, Int>(), store.grants())
        } finally {
            blocked.countDown()
            thread.shutdownNow()
            transfers.dispatcher = Dispatchers.IO
        }
        transfers.importDocuments(ENGINE, listOf(store.folder("again").file("t", tokens).ref))
        assertEquals(listOf("$ENGINE-tokens.txt"), (outcome() as TransferOutcome.Imported).report.imported)
    }

    @Test
    fun eachEngineKeepsItsOwnOutcome() {
        transfers.importDocuments(ENGINE, listOf(store.folder("a").file("t", tokens).ref))
        transfers.importDocuments(OTHER, listOf(store.folder("b").file("t", tokens).ref))

        outcome(ENGINE)
        outcome(OTHER)
        assertEquals(setOf(ENGINE, OTHER), transfers.outcomes.value.keys)
        transfers.outcomeShown(ENGINE)
        assertEquals(setOf(OTHER), transfers.outcomes.value.keys)
    }

    @Test
    fun theGrantIsPersistedForTheTransferAndReleasedAfter() {
        var during = emptyMap<String, Int>()
        val picked = folderWithTheEngine().apply { children.first().onRead = { during = store.grants() } }

        transfers.importFolder(ENGINE, picked.ref)
        outcome()

        assertEquals(mapOf(picked.ref to DocumentStore.READ), during)
        assertEquals(emptyMap<String, Int>(), store.grants())
    }

    @Test
    fun aCancelDoesntWaitForAFolderListingThatHangs() {
        val listing = CountDownLatch(1)
        val release = CountDownLatch(1)
        val picked = folderWithTheEngine().apply { onList = { listing.countDown(); release.await(10, TimeUnit.SECONDS) } }

        try {
            transfers.importFolder(ENGINE, picked.ref)
            assertTrue(listing.await(10, TimeUnit.SECONDS))
            transfers.cancel(ENGINE)

            idle()
            assertTrue(transfers.outcomes.value.isEmpty())
        } finally {
            release.countDown()
        }
    }

    @Test
    fun aCancellingTransferKeepsTheEngineBusyUntilItHasFinished() {
        val reading = CountDownLatch(1)
        val releasing = CountDownLatch(1)
        val finish = CountDownLatch(1)
        val doc = store.folder("docs").file("slow", decoder).apply { onRead = { reading.countDown(); Thread.sleep(50) } }
        store.onRelease = { releasing.countDown(); finish.await(10, TimeUnit.SECONDS) }

        try {
            transfers.importDocuments(ENGINE, listOf(doc.ref))
            assertTrue(reading.await(10, TimeUnit.SECONDS))
            transfers.cancel(ENGINE)
            assertTrue(releasing.await(10, TimeUnit.SECONDS)) // the job is in its finally, cancelled but not done

            assertTrue(ENGINE in transfers.busy.value)
            transfers.importDocuments(ENGINE, listOf(store.folder("more").file("t", tokens).ref)) // refused: still busy
        } finally {
            store.onRelease = {}
            finish.countDown()
        }
        idle()
        assertTrue("the refused import never ran", transfers.outcomes.value.isEmpty())

        transfers.importDocuments(ENGINE, listOf(store.folder("again").file("t", tokens).ref))
        assertEquals(listOf("$ENGINE-tokens.txt"), (outcome() as TransferOutcome.Imported).report.imported)
    }

    // -- export --------------------------------------------------------------

    private fun installed() = runBlocking { assertTrue(installer.install(ENGINE).isSuccess) }

    @Test
    fun anExportMakesItsOwnFolderWithTheFiles() {
        installed()
        // Named after the engine's id: the test engine isn't in the app's catalog. The provider renames ours.
        val tree = store.folder("Documents").apply { folder("Marmalade STT - $ENGINE") }

        transfers.export(ENGINE, tree.ref)

        val done = outcome() as TransferOutcome.Exported
        assertEquals("Marmalade STT - $ENGINE (1)", done.folder)
        val folder = tree.children.single { it.name == done.folder }
        assertEquals(listOf("$ENGINE-enc.onnx", "$ENGINE-dec.onnx", "$ENGINE-tokens.txt", SHA256SUMS), folder.children.map { it.name })
        assertEquals(emptyMap<String, Int>(), store.grants())
    }

    @Test
    fun twoExportsIntoOneFolderShareItsGrant() {
        installed()
        runBlocking { assertTrue(installer.install(OTHER).isSuccess) }
        val tree = store.folder("Documents")
        val writing = CountDownLatch(1)
        val finish = CountDownLatch(1)
        // Only the first write blocks: the first export's, which starts alone.
        store.onWrite = { if (writing.count > 0L) { writing.countDown(); finish.await(10, TimeUnit.SECONDS) } }

        try {
            transfers.export(ENGINE, tree.ref)
            assertTrue(writing.await(10, TimeUnit.SECONDS))
            transfers.export(OTHER, tree.ref)
            assertTrue(outcome(OTHER) is TransferOutcome.Exported)

            // The first to finish leaves the grant to the one still writing.
            assertEquals(mapOf(tree.ref to (DocumentStore.READ or DocumentStore.WRITE)), store.grants())
        } finally {
            finish.countDown()
        }
        assertTrue(outcome(ENGINE) is TransferOutcome.Exported)
        assertEquals(emptyMap<String, Int>(), store.grants())
    }

    @Test
    fun aFailedExportDeletesItsOwnFolder() {
        installed()
        val tree = store.folder("Documents")
        store.failCreateAfter = 2

        transfers.export(ENGINE, tree.ref)

        assertEquals(TransferOutcome.ExportFailed(ENGINE, ExportFailure.WRITE), outcome())
        assertEquals(emptyList<String>(), tree.children.map { it.name })
    }

    @Test
    fun aCancelledExportDeletesItsOwnFolderAndPublishesNothing() {
        installed()
        val tree = store.folder("Documents")
        val writing = CountDownLatch(1)
        store.onWrite = { writing.countDown(); Thread.sleep(50) }

        transfers.export(ENGINE, tree.ref)
        assertTrue(writing.await(10, TimeUnit.SECONDS))
        transfers.cancel(ENGINE)

        idle()
        assertTrue(transfers.outcomes.value.isEmpty())
        eventually { tree.children.isEmpty() } // the undo isn't waited for
    }

    @Test
    fun aCancelDoesntWaitForAnExportWriteThatHangs() {
        installed()
        val tree = store.folder("Documents")
        val writing = CountDownLatch(1)
        val release = CountDownLatch(1)
        store.onWrite = { writing.countDown(); release.await(10, TimeUnit.SECONDS) }

        try {
            transfers.export(ENGINE, tree.ref)
            assertTrue(writing.await(10, TimeUnit.SECONDS))
            transfers.cancel(ENGINE)

            idle()
            assertTrue(transfers.outcomes.value.isEmpty())
        } finally {
            store.onWrite = {}
            release.countDown()
        }
        eventually { tree.children.isEmpty() }
    }

    /**
     * #302: the cancel comes while the provider hasn't answered yet for the [nth] document it makes (the folder is
     * the first). It is there already, or soon, and the undo doesn't know of it: nothing of ours may stay behind.
     */
    private fun cancelWhileCreating(nth: Int, leftMeanwhile: List<String>) {
        installed()
        val tree = store.folder("Documents")
        val creating = CountDownLatch(1)
        val release = CountDownLatch(1)
        var creates = 0
        store.onCreated = { if (++creates == nth) { creating.countDown(); release.await(10, TimeUnit.SECONDS) } }

        try {
            transfers.export(ENGINE, tree.ref)
            assertTrue(creating.await(10, TimeUnit.SECONDS))
            transfers.cancel(ENGINE)
            idle()
            // The undo has deleted what it knows of.
            eventually { tree.children.single().children.map { it.name } == leftMeanwhile }
        } finally {
            store.onCreated = {}
            release.countDown()
        }
        eventually { tree.children.isEmpty() }
        assertTrue(transfers.outcomes.value.isEmpty())
    }

    @Test
    fun aFileMadeAfterTheCancelIsDeletedWithItsFolder() = cancelWhileCreating(nth = 3, leftMeanwhile = listOf("$ENGINE-dec.onnx"))

    @Test
    fun aFolderMadeAfterTheCancelIsDeleted() = cancelWhileCreating(nth = 1, leftMeanwhile = emptyList())

    @Test
    fun aFolderAPartialListingHidIsNeverWrittenOrDeleted() {
        installed()
        // A cloud listing still loading: the folder the provider hands back was there, unlisted.
        val tree = store.folder("Documents")
        val theirs = tree.folder("Marmalade STT - $ENGINE").apply { hidden = true; file("notes.txt", "mine".toByteArray()) }
        store.createFolderReturns = theirs

        transfers.export(ENGINE, tree.ref)

        assertEquals(TransferOutcome.ExportFailed(ENGINE, ExportFailure.WRITE), outcome())
        assertEquals(listOf("notes.txt"), theirs.children.map { it.name })
    }

    @Test
    fun aFailedExportNeverDeletesAFolderWithSomethingElseInIt() {
        installed()
        val tree = store.folder("Documents")
        store.failCreateAfter = 2 // the folder and the first file
        store.onWrite = { tree.children.single().let { f -> if (f.children.none { it.name == "synced.txt" }) f.file("synced.txt", ByteArray(1)) } }

        transfers.export(ENGINE, tree.ref)

        assertEquals(TransferOutcome.ExportFailed(ENGINE, ExportFailure.WRITE), outcome())
        assertEquals(listOf("synced.txt"), tree.children.single().children.map { it.name })
    }

    @Test
    fun aFolderHandedBackThatIsntEmptyIsNeverWrittenOrDeleted() {
        installed()
        val tree = store.folder("Documents")
        val theirs = tree.folder("Marmalade STT - $ENGINE").apply { file("notes.txt", "mine".toByteArray()) }
        store.createFolderReturns = theirs

        transfers.export(ENGINE, tree.ref)

        assertEquals(TransferOutcome.ExportFailed(ENGINE, ExportFailure.WRITE), outcome())
        assertEquals(listOf("notes.txt"), theirs.children.map { it.name })
        assertTrue(theirs in tree.children)
    }

    @Test
    fun anEmptyFolderHandedBackLosesOnlyOurFilesWhenTheExportFails() {
        installed()
        val tree = store.folder("Documents")
        val theirs = tree.folder("Marmalade STT - $ENGINE")
        store.createFolderReturns = theirs
        store.failCreateAfter = 2

        transfers.export(ENGINE, tree.ref)

        assertEquals(TransferOutcome.ExportFailed(ENGINE, ExportFailure.WRITE), outcome())
        assertTrue(theirs in tree.children)
        assertEquals(emptyList<String>(), theirs.children.map { it.name })
    }

    @Test
    fun aProviderThatCantListLeavesTheNewFolderAloneAndWritesNothing() {
        installed()
        val tree = store.folder("Documents").apply { listingFails = true }
        store.newFoldersCantList = true

        transfers.export(ENGINE, tree.ref)

        assertEquals(TransferOutcome.ExportFailed(ENGINE, ExportFailure.WRITE), outcome())
        assertEquals(emptyList<String>(), tree.children.flatMap { it.children }.map { it.name })
    }

    /**
     * A document tree in memory. Refs are "doc:<n>". Every failure is an [IOException], as
     * [AndroidDocumentStore] maps them; [treeRootThrows] is the one exception.
     */
    private class FakeStore : DocumentStore {
        val nodes = mutableMapOf<String, Node>()
        val opened = mutableListOf<String>()
        private val persisted = mutableMapOf<String, Int>()
        var treeRootThrows = false
        var createFolderReturns: Node? = null
        var newFoldersCantList = false
        @Volatile var onWrite: () -> Unit = {}
        @Volatile var onRelease: () -> Unit = {}

        /** Runs in the provider once it has made a folder or a file, before it answers. */
        @Volatile var onCreated: () -> Unit = {}

        /** The persisted grants: uri → modes. */
        fun grants(): Map<String, Int> = synchronized(persisted) { persisted.toMap() }

        /** Creates (files and folders) that succeed before the rest fail; null = all succeed. */
        var failCreateAfter: Int? = null
        private var created = 0
        private var next = 0

        inner class Node(val name: String, val parent: Node?, var bytes: ByteArray?) {
            val ref = "doc:${next++}"
            val children = mutableListOf<Node>()
            var listingFails = false
            var openFails = false
            var hidden = false
            var onRead: () -> Unit = {}
            var onList: () -> Unit = {}
            val entry get() = DocumentStore.Entry(ref, ref, name, bytes?.size?.toLong(), bytes == null)

            fun file(name: String, content: ByteArray) = Node(name, this, content).also { children += it; nodes[it.ref] = it }
            fun folder(name: String) = Node(name, this, null).also { children += it; nodes[it.ref] = it }
        }

        fun folder(name: String) = Node(name, null, null).also { nodes[it.ref] = it }

        private fun node(ref: String) = nodes[ref] ?: throw IOException("No such document")

        override fun describe(doc: String) = node(doc).entry
        override fun treeRoot(tree: String): DocumentStore.Entry {
            if (treeRootThrows) throw IllegalArgumentException("Invalid URI")
            return node(tree).entry
        }

        override fun children(folder: DocumentStore.Entry): List<DocumentStore.Entry> {
            val n = node(folder.ref)
            n.onList()
            if (n.listingFails) throw IOException("No listing")
            return n.children.filterNot { it.hidden }.map { it.entry }
        }

        private fun mayCreate() {
            val limit = failCreateAfter ?: return
            if (created++ >= limit) throw IOException("Provider refused")
        }

        override fun createFolder(parent: DocumentStore.Entry, name: String): DocumentStore.Entry {
            mayCreate()
            createFolderReturns?.let { return it.entry }
            val p = node(parent.ref)
            var unique = name
            var i = 1
            while (p.children.any { it.name == unique }) unique = "$name (${i++})"
            return p.folder(unique).also { it.listingFails = newFoldersCantList; onCreated() }.entry
        }

        override fun createFile(parent: DocumentStore.Entry, name: String): DocumentStore.Entry {
            mayCreate()
            return node(parent.ref).file(name, ByteArray(0)).also { onCreated() }.entry
        }

        override fun delete(doc: DocumentStore.Entry) {
            val n = node(doc.ref)
            n.parent?.children?.remove(n)
            nodes.remove(doc.ref)
        }

        override fun openInput(doc: String): InputStream {
            val n = node(doc)
            if (n.openFails) throw IOException("Revoked")
            opened += doc
            val inner = ByteArrayInputStream(n.bytes ?: throw IOException("A folder"))
            return object : InputStream() {
                override fun read(): Int = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    n.onRead()
                    return inner.read(b, off, minOf(len, 8_192))
                }
            }
        }

        override fun openOutput(doc: DocumentStore.Entry): OutputStream {
            val n = node(doc.ref)
            return object : ByteArrayOutputStream() {
                override fun write(b: ByteArray, off: Int, len: Int) {
                    onWrite()
                    super.write(b, off, len)
                }

                override fun close() {
                    n.bytes = toByteArray()
                }
            }
        }

        override fun persistedModes(uri: String): Int = synchronized(persisted) { persisted[uri] ?: 0 }

        override fun persist(uri: String, modes: Int): Boolean {
            synchronized(persisted) { persisted[uri] = (persisted[uri] ?: 0) or modes }
            return true
        }

        override fun release(uri: String, modes: Int) {
            onRelease()
            synchronized(persisted) {
                val left = (persisted[uri] ?: 0) and modes.inv()
                if (left == 0) persisted.remove(uri) else persisted[uri] = left
            }
        }
    }

    private companion object {
        const val ENGINE = "test-engine"
        const val OTHER = "other-engine"
    }
}
