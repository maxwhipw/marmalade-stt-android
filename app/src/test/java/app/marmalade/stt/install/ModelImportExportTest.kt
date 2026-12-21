package app.marmalade.stt.install

import app.marmalade.stt.BuildConfig
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Model import and export (#211): the verify-before-touch rule of
 * [ModelInstaller.importFiles] and [ModelInstaller.exportFiles], on a synthetic
 * three-file engine (as [ModelInstallerTest]).
 */
class ModelImportExportTest {

    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var filesDir: File
    private lateinit var fetcher: FakeFetcher
    private lateinit var installer: TestInstaller
    private lateinit var engine: SttEngineDescriptor
    /** How many more times the engine answers "busy" to [EngineRelease.swapIfIdle]. */
    @Volatile private var busyFor = 0

    private val encoder = Random(1).nextBytes(300_000)
    private val decoder = Random(2).nextBytes(500_000)
    private val tokens = Random(3).nextBytes(20_000)

    private val models get() = File(filesDir, "models")
    private val finalDir get() = File(models, ENGINE)
    private val staging get() = File(models, "$ENGINE.partial")

    @Before
    fun setUp() {
        filesDir = temp.newFolder("files")
        fetcher = FakeFetcher()
        engine = engine()
        installer = newInstaller()
    }

    private fun newInstaller() = TestInstaller(
        ModelFilesDir { filesDir },
        fetcher,
        object : EngineRelease {
            override fun release(engineId: String) = Unit

            override fun swapIfIdle(engineId: String, swap: () -> Unit): Boolean {
                if (busyFor <= 0) return super.swapIfIdle(engineId, swap)
                busyFor--
                return false
            }
        },
    ).also { it.engines[ENGINE] = engine }

    private fun engine(): SttEngineDescriptor {
        val files = listOf(
            Triple(FileRole.ENCODER, "enc.onnx", encoder),
            Triple(FileRole.DECODER, "dec.onnx", decoder),
            Triple(FileRole.TOKENS, "tokens.txt", tokens),
        ).map { (role, name, bytes) ->
            val url = "https://test/v1/$ENGINE-$name"
            fetcher.files[url] = bytes
            ModelFile(role, name, url, sha256(bytes), bytes.size.toLong())
        }
        return SttEngineDescriptor(
            id = ENGINE, displayName = "Test", description = 0, family = EngineFamily.WHISPER,
            languages = listOf("en"), licenseId = "MIT", licenseKey = "test", files = files,
        )
    }

    /** A pick of [bytes]; [opened] counts how often it was read. */
    private inner class Pick(val label: String, val bytes: ByteArray, val hint: Long? = bytes.size.toLong()) {
        var opened = 0
        var read = 0L
        fun pick() = ImportPick(label, hint) {
            opened++
            object : InputStream() {
                val inner = ByteArrayInputStream(bytes)
                override fun read(): Int = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len).also { if (it > 0) read += it }
            }
        }
    }

    private suspend fun import(vararg picks: ImportPick): ImportReport = installer.importFiles(ENGINE, picks.toList()).getOrThrow()

    private fun assertInstalled() {
        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        val model = installer.installedModel(ENGINE)!!
        assertArrayEquals(encoder, model.path(FileRole.ENCODER).readBytes())
        assertArrayEquals(decoder, model.path(FileRole.DECODER).readBytes())
        assertArrayEquals(tokens, model.path(FileRole.TOKENS).readBytes())
        assertFalse("staging is gone", staging.exists())
    }

    // -- import ------------------------------------------------------------

    @Test
    fun theRightFilesInstallUnderTheCatalogNamesWhateverTheyAreCalled() = runTest {
        // Labels that would escape the engine's dirs, or name another file, if they were ever a path.
        val report = import(
            Pick("../../evil-1", encoder).pick(),
            Pick("dec.onnx", tokens, hint = null).pick(),
            Pick("/tmp/evil-2", decoder).pick(),
            Pick("../$ENGINE/evil-3", Random(4).nextBytes(77)).pick(),
        )

        // Sized picks are read first.
        assertEquals(listOf("$ENGINE-enc.onnx", "$ENGINE-dec.onnx", "$ENGINE-tokens.txt"), report.imported)
        assertTrue(report.installed)
        assertInstalled()
        assertEquals(setOf("enc.onnx", "dec.onnx", "tokens.txt", ModelInstaller.RECORD_FILE), finalDir.list()!!.toSet())
        // Nothing anywhere under the test's root but the engine's own dir, and no label became a name.
        val everything = temp.root.walkTopDown().filter { it != temp.root }.map { it.relativeTo(temp.root).path }.toList()
        assertEquals(listOf("files", "files/models", "files/models/$ENGINE") + finalDir.list()!!.sorted().map { "files/models/$ENGINE/$it" }, everything.sorted())
        assertTrue(everything.none { "evil" in it })
        assertTrue("no network", fetcher.requests.isEmpty())
    }

    @Test
    fun aFileOfNoSizeOfTheEngineIsRefusedUnread() = runTest {
        val photo = Pick("photo.jpg", Random(9).nextBytes(123_456))

        val report = import(photo.pick())

        assertEquals(listOf(RefusedPick("photo.jpg", ImportRefusal.NOT_THIS_ENGINE)), report.refused)
        assertEquals(0, photo.opened)
        assertEquals(3, report.missing)
        assertEquals(InstallState.NotInstalled, installer.state(ENGINE).value)
    }

    @Test
    fun aRightSizeWrongHashFileIsDamagedAndKeptOut() = runTest {
        val wrong = tokens.copyOf().also { it[100] = (it[100] + 1).toByte() }

        val report = import(Pick("tokens.txt", wrong).pick())

        assertEquals(listOf(RefusedPick("tokens.txt", ImportRefusal.DAMAGED)), report.refused)
        assertFalse(File(staging, "tokens.txt").exists())
        assertEquals(emptyList<String>(), staging.list().orEmpty().toList())
        assertEquals(InstallState.NotInstalled, installer.state(ENGINE).value)
    }

    @Test
    fun anOversizedStreamStopsAtTheLargestMissingFile() = runTest {
        // No size stated, and a stated size that lies: both are cut off at the cap.
        val huge = Pick("big.bin", Random(8).nextBytes(5_000_000), hint = null)
        val liar = Pick("liar.bin", Random(10).nextBytes(5_000_000), hint = tokens.size.toLong())

        val report = import(huge.pick(), liar.pick())

        assertEquals(ImportRefusal.NOT_THIS_ENGINE, report.refused[0].reason)
        assertEquals(ImportRefusal.NOT_THIS_ENGINE, report.refused[1].reason)
        // One buffer past the cap at most: the decoder's size unsized, the stated size for the liar.
        assertTrue("read ${huge.read}", huge.read <= decoder.size + BUFFER)
        assertTrue("read ${liar.read}", liar.read <= tokens.size + BUFFER)
        assertEquals(emptyList<String>(), staging.list().orEmpty().toList())
    }

    @Test
    fun aStreamOneByteLongerThanItsStatedSizeIsRefused() = runTest {
        // The copy is reserved at the stated size, so it may not write more (#211 round 2).
        val longer = Pick("tokens.txt", tokens + byteArrayOf(0), hint = tokens.size.toLong())

        val report = import(longer.pick())

        assertEquals(listOf(RefusedPick("tokens.txt", ImportRefusal.NOT_THIS_ENGINE)), report.refused)
        assertEquals(emptyList<String>(), staging.list().orEmpty().toList())
    }

    @Test
    fun theSameFileTwiceIsADuplicate() = runTest {
        val first = Pick("a", tokens)
        val again = Pick("b", tokens)
        val unsized = Pick("c", tokens, hint = null)

        val report = import(first.pick(), again.pick(), unsized.pick())

        assertEquals(listOf("$ENGINE-tokens.txt"), report.imported)
        assertEquals(listOf(RefusedPick("b", ImportRefusal.DUPLICATE), RefusedPick("c", ImportRefusal.DUPLICATE)), report.refused)
        assertEquals("a sized duplicate is refused unread", 0, again.opened)
        assertEquals(2, report.missing)
    }

    @Test
    fun aPartialImportWaitsAsAPausedDownloadAndTheDownloadFetchesOnlyTheRest() = runTest {
        val report = import(Pick("enc", encoder).pick(), Pick("tok", tokens).pick())

        assertEquals(1, report.missing)
        assertFalse(report.installed)
        assertEquals(InstallState.Paused((encoder.size + tokens.size).toLong(), engine.sizeBytes), installer.state(ENGINE).value)

        assertTrue(installer.install(ENGINE).isSuccess)
        assertEquals(listOf(engine.file(FileRole.DECODER).url to 0L), fetcher.requests)
        assertInstalled()
    }

    @Test
    fun aSecondImportCompletesAPartialOne() = runTest {
        import(Pick("enc", encoder).pick())
        val report = import(Pick("dec", decoder).pick(), Pick("tok", tokens).pick())

        assertTrue(report.installed)
        assertInstalled()
    }

    @Test
    fun aMatchedFileReplacesADownloadsPartialOfIt() = runTest {
        staging.mkdirs()
        File(staging, "dec.onnx.part").writeBytes(decoder.copyOf(1_000))

        import(Pick("dec", decoder).pick())

        assertFalse(File(staging, "dec.onnx.part").exists())
        assertArrayEquals(decoder, File(staging, "dec.onnx").readBytes())
    }

    @Test
    fun unreadablePicksAreRefusedAndTheRestGoOn() = runTest {
        val cantOpen = ImportPick("gone", tokens.size.toLong()) { throw IOException("revoked") }
        val breaks = ImportPick("flaky", decoder.size.toLong()) {
            object : InputStream() {
                override fun read(): Int = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int = throw IOException("provider died")
            }
        }

        val report = import(cantOpen, breaks, Pick("enc", encoder).pick())

        assertEquals(
            listOf(RefusedPick("gone", ImportRefusal.UNREADABLE), RefusedPick("flaky", ImportRefusal.UNREADABLE)),
            report.refused,
        )
        assertEquals(listOf("$ENGINE-enc.onnx"), report.imported)
    }

    @Test
    fun withoutRoomForTheRestNothingIsCopied() = runTest {
        installer.usableSpace = 10_000L
        val pick = Pick("enc", encoder)

        val result = installer.importFiles(ENGINE, listOf(pick.pick()))

        assertEquals(InstallFailure.NO_SPACE, (result.exceptionOrNull() as InstallException).failure)
        assertEquals(0, pick.opened)
    }

    @Test
    fun anInstalledEngineReadsNothing() = runTest {
        assertTrue(installer.install(ENGINE).isSuccess)
        val pick = Pick("enc", encoder)

        val report = import(pick.pick())

        assertTrue(report.installed)
        assertEquals(0, pick.opened)
        assertInstalled()
    }

    @Test
    fun anUpdateOverPreviousFilesWaitsForAnIdleEngine() = runTest {
        // Installed from an older catalog; this one replaced the encoder.
        assertTrue(installer.install(ENGINE).isSuccess)
        val q4 = Random(13).nextBytes(180_000)
        val newEncoder = ModelFile(FileRole.ENCODER, "enc.q4.onnx", "https://test/v2/$ENGINE-enc.q4.onnx", sha256(q4), q4.size.toLong())
        engine = with(SttEngineCatalog) { engine.replacingFiles(listOf(newEncoder) + engine.files.drop(1)) }
        installer = newInstaller()
        assertEquals(InstallState.NotInstalled, installer.update(ENGINE).value)
        busyFor = 2

        val report = import(Pick("q4", q4).pick(), Pick("dec", decoder).pick(), Pick("tok", tokens).pick())

        assertTrue(report.installed)
        assertEquals(List(2) { ModelInstaller.SWAP_WAIT_MS }, installer.swapWaits)
        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        assertEquals(null, installer.update(ENGINE).value)
        assertFalse(installer.installedModel(ENGINE)!!.previousFormat)
        assertArrayEquals(q4, File(finalDir, "enc.q4.onnx").readBytes())
        assertFalse(File(finalDir, "enc.onnx").exists())
    }

    @Test
    fun aPartialUpdateKeepsThePreviousFilesRunning() = runTest {
        assertTrue(installer.install(ENGINE).isSuccess)
        val q4 = Random(13).nextBytes(180_000)
        val newEncoder = ModelFile(FileRole.ENCODER, "enc.q4.onnx", "https://test/v2/$ENGINE-enc.q4.onnx", sha256(q4), q4.size.toLong())
        engine = with(SttEngineCatalog) { engine.replacingFiles(listOf(newEncoder) + engine.files.drop(1)) }
        installer = newInstaller()

        val report = import(Pick("q4", q4).pick())

        assertEquals(2, report.missing)
        assertEquals(InstallState.Installed, installer.state(ENGINE).value)
        assertEquals(InstallState.Paused(q4.size.toLong(), engine.sizeBytes), installer.update(ENGINE).value)
        assertTrue(installer.installedModel(ENGINE)!!.previousFormat)
    }

    // -- a damaged install (#211 round 1) ---------------------------------

    /** Installed, then one file damaged at its size and found by "Check files". */
    private suspend fun installAndDamageTheDecoder() {
        assertTrue(installer.install(ENGINE).isSuccess)
        File(finalDir, "dec.onnx").writeBytes(decoder.copyOf().also { it[0] = (it[0] + 1).toByte() })
        assertEquals(InstallState.Corrupt(CorruptProblem.DAMAGED, "dec.onnx"), installer.verify(ENGINE, deep = true))
        fetcher.requests.clear()
    }

    @Test
    fun aPlainRefreshKeepsADamagedEngineDamaged() = runTest {
        installAndDamageTheDecoder()

        assertEquals(InstallState.Corrupt(CorruptProblem.DAMAGED, "dec.onnx"), installer.verify(ENGINE))
        assertEquals(InstallState.Corrupt(CorruptProblem.DAMAGED, "dec.onnx"), installer.state(ENGINE).value)
    }

    @Test
    fun anImportOverADamagedEngineReadsAndReplacesItsFiles() = runTest {
        installAndDamageTheDecoder()
        val dec = Pick("dec", decoder)

        val report = import(Pick("enc", encoder).pick(), dec.pick(), Pick("tok", tokens).pick())

        assertTrue(report.installed)
        assertEquals(1, dec.opened)
        assertInstalled()
        assertEquals(InstallState.Installed, installer.verify(ENGINE, deep = true))
    }

    @Test
    fun aPartialImportOverADamagedEngineKeepsItDamaged() = runTest {
        installAndDamageTheDecoder()

        val report = import(Pick("dec", decoder).pick())

        assertFalse(report.installed)
        assertEquals(2, report.missing)
        // A repair under way, like a paused download; the damaged files still don't load.
        assertEquals(InstallState.Paused(decoder.size.toLong(), engine.sizeBytes), installer.state(ENGINE).value)
        assertNull(installer.installedModel(ENGINE))
        assertArrayEquals(decoder, File(staging, "dec.onnx").readBytes())
    }

    @Test
    fun aDamagedEngineIsNotLoadedAndStaysDamagedAfterARestart() = runTest {
        installAndDamageTheDecoder()

        assertNull(installer.installedModel(ENGINE))
        installer = newInstaller() // a new process
        assertEquals(InstallState.Corrupt(CorruptProblem.DAMAGED, "dec.onnx"), installer.state(ENGINE).value)
        assertNull(installer.installedModel(ENGINE))
    }

    @Test
    fun aCancelledRepairResumesAsARepair() = runTest {
        installAndDamageTheDecoder()
        val stalled = fetcher.blockAfter(engine.file(FileRole.ENCODER).url, 1_000)
        val repair = async(Dispatchers.IO) { installer.install(ENGINE) }
        withContext(Dispatchers.IO) { assertTrue(stalled.await(10, java.util.concurrent.TimeUnit.SECONDS)) }
        repair.cancel()
        withContext(Dispatchers.IO) { withTimeout(5_000) { repair.join() } }
        assertEquals(InstallState.Paused(1_000L, engine.sizeBytes), installer.state(ENGINE).value)
        assertNull(installer.installedModel(ENGINE))

        installer = newInstaller() // and a restart between, for good measure
        assertTrue(installer.install(ENGINE).isSuccess)

        assertTrue(engine.file(FileRole.DECODER).url to 0L in fetcher.requests)
        assertInstalled()
        assertEquals(InstallState.Installed, installer.verify(ENGINE, deep = true))
    }

    @Test
    fun aFailedOrDiscardedRepairStaysDamagedUntilAFullInstall() = runTest {
        installAndDamageTheDecoder()
        fetcher.failAfter[engine.file(FileRole.DECODER).url] = 1_000

        assertTrue(installer.install(ENGINE).isFailure)
        assertTrue(installer.state(ENGINE).value is InstallState.Failed)
        assertNull(installer.installedModel(ENGINE))
        assertTrue(installer.discardDownload(ENGINE).isSuccess)
        assertEquals(InstallState.Corrupt(CorruptProblem.DAMAGED, "dec.onnx"), installer.state(ENGINE).value)

        fetcher.offline = false
        assertTrue(installer.install(ENGINE).isSuccess)
        assertInstalled()
        assertFalse(File(finalDir, ModelInstaller.DAMAGED_MARK).exists())
    }

    @Test
    fun aDeepCheckThatPassesOrAnUninstallClearsTheMark() = runTest {
        installAndDamageTheDecoder()
        File(finalDir, "dec.onnx").writeBytes(decoder) // put right by hand

        assertEquals(InstallState.Corrupt(CorruptProblem.DAMAGED, "dec.onnx"), installer.verify(ENGINE))
        assertEquals(InstallState.Installed, installer.verify(ENGINE, deep = true))
        assertTrue(installer.installedModel(ENGINE) != null)

        installAndDamageTheDecoderAgain()
        assertTrue(installer.uninstall(ENGINE).isSuccess)
        assertEquals(InstallState.NotInstalled, installer.state(ENGINE).value)
        assertTrue(installer.install(ENGINE).isSuccess)
        assertInstalled()
    }

    private suspend fun installAndDamageTheDecoderAgain() {
        File(finalDir, "dec.onnx").writeBytes(decoder.copyOf().also { it[0] = (it[0] + 1).toByte() })
        assertEquals(InstallState.Corrupt(CorruptProblem.DAMAGED, "dec.onnx"), installer.verify(ENGINE, deep = true))
    }

    @Test
    fun downloadAgainOverADamagedEngineFetchesAndReplacesIt() = runTest {
        installAndDamageTheDecoder()

        assertTrue(installer.install(ENGINE).isSuccess)

        assertEquals(engine.files.map { it.url to 0L }, fetcher.requests)
        assertInstalled()
        assertEquals(InstallState.Installed, installer.verify(ENGINE, deep = true))
    }

    // -- room, cancel and leftovers (#211 round 1) --------------------------

    @Test
    fun theScratchCopyNeedsRoomBesideADownloadsPartialOfTheSameFile() = runTest {
        staging.mkdirs()
        File(staging, "dec.onnx.part").writeBytes(decoder.copyOf(400_000))
        // Room for the rest of the engine as #155 counts it (the .part as written), not for a
        // full copy of the decoder beside its .part.
        installer.usableSpace = ModelInstaller.FREE_SPACE_MARGIN_BYTES + 450_000L
        val pick = Pick("dec", decoder)

        val result = installer.importFiles(ENGINE, listOf(pick.pick()))

        assertEquals(InstallFailure.NO_SPACE, (result.exceptionOrNull() as InstallException).failure)
        assertEquals(0, pick.opened)
        assertEquals(400_000L, File(staging, "dec.onnx.part").length())

        installer.usableSpace = ModelInstaller.FREE_SPACE_MARGIN_BYTES + 600_000L
        assertEquals(listOf("$ENGINE-dec.onnx"), import(Pick("dec", decoder).pick()).imported)
        assertFalse(File(staging, "dec.onnx.part").exists())
    }

    @Test
    fun aCancelStopsAReadThatHangsAndFreesTheEngine() = runTest {
        val reading = java.util.concurrent.CountDownLatch(1)
        val closed = java.util.concurrent.CountDownLatch(1)
        val stalled = ImportPick("stalled", decoder.size.toLong()) {
            object : InputStream() {
                override fun read(): Int = throw UnsupportedOperationException()
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    reading.countDown()
                    closed.await(10, java.util.concurrent.TimeUnit.SECONDS)
                    throw IOException("closed")
                }
                override fun close() = closed.countDown()
            }
        }
        val job = async(Dispatchers.IO) { installer.importFiles(ENGINE, listOf(stalled)) }
        withContext(Dispatchers.IO) { assertTrue(reading.await(10, java.util.concurrent.TimeUnit.SECONDS)) }

        val started = System.nanoTime()
        job.cancel()
        withContext(Dispatchers.IO) { withTimeout(5_000) { job.join() } }

        assertTrue("cancel took ${(System.nanoTime() - started) / 1_000_000} ms", System.nanoTime() - started < 3_000_000_000L)
        assertEquals(0L, closed.count)
        assertFalse(File(staging, ModelInstaller.IMPORT_SCRATCH).exists())
        // The engine's lock is free: the next import runs.
        assertEquals(listOf("$ENGINE-tokens.txt"), withContext(Dispatchers.IO) { withTimeout(5_000) { import(Pick("tok", tokens).pick()) } }.imported)
    }

    @Test
    fun aCancelDoesntWaitForAnOpenThatHangs() = runTest {
        val opening = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val hung = ImportPick("hung", tokens.size.toLong()) {
            opening.countDown()
            release.await(10, java.util.concurrent.TimeUnit.SECONDS) // deaf to interrupts, like a binder call
            ByteArrayInputStream(tokens)
        }
        val job = async(Dispatchers.IO) { installer.importFiles(ENGINE, listOf(hung)) }
        try {
            withContext(Dispatchers.IO) { assertTrue(opening.await(10, java.util.concurrent.TimeUnit.SECONDS)) }

            job.cancel()
            withContext(Dispatchers.IO) { withTimeout(3_000) { job.join() } }

            assertTrue(withContext(Dispatchers.IO) { withTimeout(5_000) { import(Pick("enc", encoder).pick()) } }.imported.isNotEmpty())
        } finally {
            release.countDown()
            job.cancel()
        }
    }

    @Test
    fun aScratchCopyLeftByAProcessDeathIsDeletedAtTheNextProbe() = runTest {
        staging.mkdirs()
        File(staging, ModelInstaller.IMPORT_SCRATCH).writeBytes(Random(5).nextBytes(123_000))
        installer = newInstaller() // a new process

        assertEquals(InstallState.NotInstalled, installer.state(ENGINE).value)
        assertFalse(File(staging, ModelInstaller.IMPORT_SCRATCH).exists())
    }

    @Test
    fun theEnginesFilesListedLastInABigFolderStillInstall() = runTest {
        // A Downloads folder: 300 files of other sizes first (refused unread, so they don't count
        // against the cap), then the engine's, sized and unsized.
        val junk = List(300) { Pick("junk-$it", Random(it).nextBytes(10 + it)) }
        val real = listOf(Pick("enc", encoder), Pick("dec", decoder, hint = null), Pick("tok", tokens, hint = null))

        val report = import(*(junk + real).map { it.pick() }.toTypedArray())

        assertTrue(report.installed)
        assertEquals(0, junk.sumOf { it.opened })
        assertInstalled()
    }

    @Test
    fun aHugeFolderIsReadNoFurtherThanItsFirstPicks() = runTest {
        val junk = List(300) { Pick("junk-$it", Random(it).nextBytes(10), hint = null) }

        val report = import(*junk.map { it.pick() }.toTypedArray())

        assertEquals(300, report.refused.size)
        assertEquals(ModelInstaller.MAX_IMPORT_PICKS, junk.count { it.opened > 0 })
        assertEquals(0, junk.drop(ModelInstaller.MAX_IMPORT_PICKS).sumOf { it.opened })
    }

    // -- export ------------------------------------------------------------

    /** An export folder in memory. */
    private class Folder : ExportTarget {
        val files = linkedMapOf<String, ByteArrayOutputStream>()
        override fun create(name: String): OutputStream = ByteArrayOutputStream().also { files[name] = it }
    }

    @Test
    fun anExportWritesTheDownloadNamesAndAChecksumList() = runTest {
        assertTrue(installer.install(ENGINE).isSuccess)
        val folder = Folder()

        val written = installer.exportFiles(ENGINE, folder).getOrThrow()

        val names = listOf("$ENGINE-enc.onnx", "$ENGINE-dec.onnx", "$ENGINE-tokens.txt", SHA256SUMS)
        assertEquals(names, written)
        assertEquals(names, folder.files.keys.toList())
        assertArrayEquals(encoder, folder.files.getValue("$ENGINE-enc.onnx").toByteArray())
        assertArrayEquals(tokens, folder.files.getValue("$ENGINE-tokens.txt").toByteArray())
        val sums = "${sha256(encoder)}  $ENGINE-enc.onnx\n${sha256(decoder)}  $ENGINE-dec.onnx\n${sha256(tokens)}  $ENGINE-tokens.txt\n"
        assertEquals(sums, folder.files.getValue(SHA256SUMS).toString(Charsets.US_ASCII.name()))
    }

    @Test
    fun anExportedFolderImportsOnAnotherPhone() = runTest {
        assertTrue(installer.install(ENGINE).isSuccess)
        val folder = Folder()
        installer.exportFiles(ENGINE, folder).getOrThrow()
        filesDir = temp.newFolder("other-phone")
        installer = newInstaller()

        val picks = folder.files.filterKeys { it != SHA256SUMS }.map { (name, bytes) -> Pick(name, bytes.toByteArray()).pick() }
        assertTrue(import(*picks.toTypedArray()).installed)
        assertInstalled()
    }

    @Test
    fun aDamagedFileStopsTheExportAndShows() = runTest {
        assertTrue(installer.install(ENGINE).isSuccess)
        File(finalDir, "dec.onnx").writeBytes(decoder.copyOf().also { it[0] = (it[0] + 1).toByte() })
        val folder = Folder()

        val failure = installer.exportFiles(ENGINE, folder).exceptionOrNull() as ExportException

        assertEquals(ExportFailure.DAMAGED, failure.failure)
        assertEquals(InstallState.Corrupt(CorruptProblem.DAMAGED, "dec.onnx"), installer.state(ENGINE).value)
        assertFalse(SHA256SUMS in folder.files)
        // Marked (#217): it doesn't load, and the next export writes nothing at all.
        assertNull(installer.installedModel(ENGINE))
        val again = Folder()
        assertEquals(ExportFailure.DAMAGED, (installer.exportFiles(ENGINE, again).exceptionOrNull() as ExportException).failure)
        assertTrue(again.files.isEmpty())
    }

    @Test
    fun aFolderThatWontTakeAFileFailsAsWrite() = runTest {
        assertTrue(installer.install(ENGINE).isSuccess)

        val failure = installer.exportFiles(ENGINE) { throw IOException("read-only") }.exceptionOrNull() as ExportException

        assertEquals(ExportFailure.WRITE, failure.failure)
    }

    @Test
    fun anExportWhileADownloadHoldsTheEngineIsBusy() = runTest {
        // An update download holds the engine's lock while it waits for an idle engine.
        assertTrue(installer.install(ENGINE).isSuccess)
        val q4 = Random(13).nextBytes(180_000)
        val url = "https://test/v2/$ENGINE-enc.q4.onnx"
        fetcher.files[url] = q4
        engine = with(SttEngineCatalog) {
            engine.replacingFiles(listOf(ModelFile(FileRole.ENCODER, "enc.q4.onnx", url, sha256(q4), q4.size.toLong())) + engine.files.drop(1))
        }
        installer = newInstaller()
        busyFor = Int.MAX_VALUE
        val waiting = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        // Held in its first wait: the seam doesn't delay, and a swap loop left spinning grows
        // swapWaits until the heap runs out (it took a merge gate's test JVM down).
        installer.onSwapWait = {
            waiting.complete(Unit)
            release.await(10, java.util.concurrent.TimeUnit.SECONDS)
        }
        val update = async(Dispatchers.IO) { installer.install(ENGINE) }
        try {
            withContext(Dispatchers.IO) { withTimeout(10_000) { waiting.await() } }

            val failure = installer.exportFiles(ENGINE, Folder()).exceptionOrNull() as ExportException

            assertEquals(ExportFailure.BUSY, failure.failure)
        } finally {
            busyFor = 0
            release.countDown()
        }
        assertTrue(withContext(Dispatchers.IO) { withTimeout(10_000) { update.await() } }.isSuccess)
    }

    @Test
    fun nothingInstalledHasNothingToExport() = runTest {
        val failure = installer.exportFiles(ENGINE, Folder()).exceptionOrNull() as ExportException

        assertEquals(ExportFailure.NOT_INSTALLED, failure.failure)
    }

    // -- links and the flavor ----------------------------------------------

    @Test
    fun theDownloadLinksAreTheCatalogUrls() {
        assertEquals(engine.files.joinToString("\n") { it.url }, downloadLinks(engine))
        for (e in SttEngineCatalog.engines) {
            assertTrue(e.id, downloadLinks(e).lines().all { it.startsWith("https://github.com/maxwhipw/marmalade-stt-engines/releases/download/") })
            // Unique within each set an export can write: the current files, and an install of the previous ones.
            assertEquals(e.id, e.files.size, e.files.map { it.downloadName }.toSet().size)
            assertEquals(e.id, e.previousFiles.size, e.previousFiles.map { it.downloadName }.toSet().size)
        }
    }

    @Test
    fun importAndExportAreInEveryFlavor() {
        // Max (#232, 2026-12-19): Play builds too, "I don't see why not".
        assertTrue(BuildConfig.FLAVOR, BuildConfig.MODEL_IMPORT_EXPORT)
    }

    private companion object {
        const val ENGINE = "test-engine"

        /** ModelInstaller's read buffer: a copy may read this far past its cap before it stops. */
        const val BUFFER = 64L * 1024L
    }
}
