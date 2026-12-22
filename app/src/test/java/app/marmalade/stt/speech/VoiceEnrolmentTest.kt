package app.marmalade.stt.speech

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.file.Files
import java.util.zip.CRC32
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * #189: voice enrolment ([enrol], [loudSample], [recordReading]), the stored voice ([VoicePrintStore]) and the
 * owner check ([OwnerCheck]) with stand-in models, including that every copy of the voice it makes is cleared.
 * The check inside a session: [VoiceIsolationTest].
 */
class VoiceEnrolmentTest {
    private lateinit var tmp: File
    private val defaultLoad = SpeakerCheck.load
    private val defaultIds = VoiceEnrolment.modelIds

    @Before
    fun setUp() {
        tmp = Files.createTempDirectory("enrol").toFile()
        VoiceEnrolment.modelIds = { IDS } // stand-in models have no files to hash; G1's own test uses real ones
    }

    @After
    fun tearDown() {
        VoiceEnrolment.modelIds = defaultIds
        VoiceEnrolment.dir = null
        SpeakerCheck.modelFile = null
        SpeakerCheck.source.installed = null
        SpeakerCheck.load = defaultLoad
        VoiceIsolation.modelDir = null
        VoiceIsolation.source.installed = null
        tmp.deleteRecursively()
    }

    /**
     * Enrol graph stand-in: the print holds the sample's sum and its first sample (or [print]'s); keeps a copy of
     * every sample ([samples]), the arrays it was handed ([given]) and the prints it made ([made]).
     */
    private class FakeEnrol(val print: ((FloatArray) -> VoicePrint)? = null) : VoxLockGraphs {
        override val hop = 256
        override val stateSize = 2
        val samples = mutableListOf<FloatArray>()
        val given = mutableListOf<FloatArray>()
        val made = mutableListOf<VoicePrint>()

        override fun enroll(sample: FloatArray): VoicePrint {
            assertEquals(VoxLock.SAMPLE, sample.size)
            samples += sample.copyOf()
            given += sample
            return (print?.invoke(sample) ?: VoicePrint(listOf(direct(sample.sum(), sample[0]), direct(1f, 2f, 3f)))).also { made += it }
        }

        override fun chunk(wav: FloatArray, voice: VoicePrint, h: FloatArray, c: FloatArray): FloatArray = error("not used")
    }

    /** Embedder stand-in: [embedding] of whatever it gets; keeps every input and every array it returned; throws with [fail]. */
    private class FakeEmbedder(var embedding: FloatArray = floatArrayOf(3f, 4f), var fail: Boolean = false) : SpeakerEmbedder {
        val inputs = mutableListOf<FloatArray>()
        val returned = mutableListOf<FloatArray>()

        override fun embed(audio: FloatArray): FloatArray {
            inputs += audio.copyOf()
            if (fail) throw IllegalStateException("model failed")
            return embedding.copyOf().also { returned += it }
        }

        override fun close() = Unit
    }

    private fun noise(samples: Int, amplitude: Double, seed: Int) =
        Random(seed).let { rng -> FloatArray(samples) { ((rng.nextDouble() * 2 - 1) * amplitude).toFloat() } }

    /** A reading: 0.5 s loud (speech to the lock rule), 0.3 s quiet, repeated; [cycles] × 0.8 s after 1 s of quiet. */
    private fun reading(cycles: Int = 12, loud: Double = 0.1): FloatArray {
        val sr = MIC_SAMPLE_RATE
        val parts = mutableListOf(noise(sr, 0.001, 1))
        repeat(cycles) { i ->
            parts += noise(sr / 2, loud, 10 + 2 * i)
            parts += noise(3 * sr / 10, 0.001, 11 + 2 * i)
        }
        return parts.reduce(FloatArray::plus)
    }

    @Test
    fun `the loudest 3 s within the first 15 s are kept, on 10 ms frames`() {
        val sr = MIC_SAMPLE_RATE
        val x = noise(20 * sr, 0.01, 1)
        // A loud 3 s from 5.0 s, and a louder one after 15 s that doesn't count.
        for (i in 5 * sr until 8 * sr) x[i] *= 10f
        for (i in 16 * sr until 19 * sr) x[i] *= 50f
        val s = loudSample(x)
        assertEquals(VoxLock.SAMPLE, s.size)
        assertArrayEquals(x.copyOfRange(5 * sr, 8 * sr), s, 0f)
        // Shorter than 3 s: all of it.
        val short = noise(2 * sr, 0.1, 2)
        assertArrayEquals(short, loudSample(short), 0f)
    }

    @Test
    fun `enrolment makes the print and the voice ID from the same loudest 3 s`() {
        val graphs = FakeEnrol()
        val embedder = FakeEmbedder()
        val r = reading()
        val done = enrol(r, graphs, embedder) as Enrolment.Done
        val picked = loudSample(r)
        assertArrayEquals(picked, graphs.samples.single(), 0f)
        assertArrayEquals(picked, embedder.inputs.single(), 0f)
        // Stored at unit length.
        assertArrayEquals(floatArrayOf(0.6f, 0.8f), done.voice.embedding, 1e-6f)
        assertEquals(picked.sum(), done.voice.print.parts[0].get(0), 1e-3f)
        // The 3 s copy both models saw and the raw voice ID are cleared once used.
        assertTrue(graphs.given.single().all { it == 0f })
        assertTrue(embedder.returned.single().all { it == 0f })
    }

    @Test
    fun `a print or voice ID that isn't finite or is all zeros fails the enrolment, and nothing is stored`() {
        VoiceEnrolment.dir = { tmp }
        val file = File(tmp, VoicePrintStore.FILE)
        val cases = listOf(
            "NaN voice ID" to (FakeEnrol() to FakeEmbedder(floatArrayOf(Float.NaN, 1f))),
            "infinite voice ID" to (FakeEnrol() to FakeEmbedder(floatArrayOf(Float.POSITIVE_INFINITY, 1f))),
            "zero voice ID" to (FakeEnrol() to FakeEmbedder(floatArrayOf(0f, 0f))),
            "NaN print" to (FakeEnrol { VoicePrint(listOf(direct(1f), direct(Float.NaN))) } to FakeEmbedder()),
            "zero print" to (FakeEnrol { VoicePrint(listOf(direct(0f, 0f), direct(0f))) } to FakeEmbedder()),
        )
        for ((name, models) in cases) {
            val (graphs, embedder) = models
            val r = VoiceEnrolment.enrolAndStore(reading(), { graphs }, { embedder })
            assertTrue("$name: $r", r is VoiceEnrolment.Result.Failed)
            assertFalse(name, file.exists())
            assertEquals(name, VoicePrintStore.Status.NONE, VoiceEnrolment.status())
            assertTrue("$name: the print is cleared", graphs.made.single().parts.all { p -> (0 until p.limit()).all { p.get(it) == 0f } })
        }
        // A good one is stored.
        assertSame(VoiceEnrolment.Result.Stored, VoiceEnrolment.enrolAndStore(reading(), { FakeEnrol() }, { FakeEmbedder() }))
        assertEquals(VoicePrintStore.Status.RECORDED, VoiceEnrolment.status())
    }

    @Test
    fun `a closed model refuses to run instead of crashing, and enrolment and the check fall back`() {
        class Counting : ClosableEmbedder() {
            var runs = 0
            var releases = 0
            override fun run(audio: FloatArray): FloatArray = floatArrayOf(1f, 0f).also { runs++ }
            override fun release() {
                releases++
            }
        }
        val e = Counting()
        e.embed(FloatArray(10))
        e.close()
        e.close()
        assertThrows(IllegalStateException::class.java) { e.embed(FloatArray(10)) }
        assertEquals("never runs after close", 1, e.runs)
        assertEquals("released once", 1, e.releases)

        // Enrolment with a model closed under it (a debug knob swapping the file): Failed, nothing stored.
        VoiceEnrolment.dir = { tmp }
        val r = VoiceEnrolment.enrolAndStore(reading(), { FakeEnrol() }, { e })
        assertTrue("$r", r is VoiceEnrolment.Result.Failed)
        assertFalse(File(tmp, VoicePrintStore.FILE).exists())
        // A session's check: learns live.
        val check = OwnerCheck({ EnrolledVoice(VoicePrint(listOf(direct(7f))), floatArrayOf(1f, 0f)) }, { e })
        assertNull(check.printFor(FloatArray(VoxLock.SAMPLE), FloatArray(VoxLock.SAMPLE)))
        assertEquals("failed", check.outcome)
    }

    @Test
    fun `a reading with under 3 s of speech is refused before any model runs`() {
        val graphs = FakeEnrol()
        val embedder = FakeEmbedder()
        // Steady noise: no frame stands 10 dB over the floor. Then 2.5 s of speech frames only.
        for (r in listOf(noise(10 * MIC_SAMPLE_RATE, 0.05, 3), reading(cycles = 5))) {
            assertSame(Enrolment.NotEnoughSpeech, enrol(r, graphs, embedder))
        }
        assertTrue(graphs.samples.isEmpty() && embedder.inputs.isEmpty())
    }

    @Test
    fun `the reading is 10 s through the session's high-pass and SoftAgc, without the platform noise suppressor`() = runTest {
        val script = List(130) { noise(HOP, 0.05, 100 + it) }
        val mic = FakeMic(script, hasPlatformAgc = false)
        var askedNs: Boolean? = null
        val progress = mutableListOf<Float>()
        val got = recordReading(openMic = { hop, ns -> assertEquals(HOP, hop); askedNs = ns; mic }) { _, s -> progress += s }
        assertEquals(false, askedNs)
        assertTrue("the mic is closed", mic.closed)
        assertEquals(10 * MIC_SAMPLE_RATE, got.size)
        val pre = HopPreprocessor(hasPlatformAgc = false)
        val expected = script.take(100).map { pre.process(it.copyOf()).audio }.reduce(FloatArray::plus)
        assertArrayEquals(expected, got, 0f)
        assertEquals(10f, progress.last(), 1e-6f)
        // A capture that ends early gives what it had.
        val short = recordReading(openMic = { _, _ -> FakeMic(script.take(30), endAfterScript = true) })
        assertEquals(30 * HOP, short.size)
    }

    /** A mic that keeps every array it emits ([emitted]); after [script], ends, or with [hang] waits until cancelled, or throws [fail]. */
    private class KeepingMic(
        private val script: List<FloatArray>,
        override val hasPlatformAgc: Boolean = true,
        private val hang: Boolean = false,
        private val fail: Exception? = null,
    ) : MicCapture {
        val emitted = mutableListOf<FloatArray>()

        @Volatile var closed = false

        override val hops: Flow<FloatArray> = flow {
            for (hop in script) emit(hop.copyOf().also { emitted += it })
            fail?.let { throw it }
            if (hang) awaitCancellation()
        }

        override fun close() {
            closed = true
        }
    }

    @Test
    fun `every hop the mic hands over is cleared once copied, and it stops at 10 s`() = runTest(timeout = TEST_TIMEOUT) {
        val script = List(130) { noise(HOP, 0.05, 200 + it) }
        for (agc in listOf(true, false)) {
            val mic = KeepingMic(script, hasPlatformAgc = agc)
            val got = recordReading(openMic = { _, _ -> mic })
            val pre = HopPreprocessor(hasPlatformAgc = agc)
            assertArrayEquals("agc $agc", script.take(100).map { pre.process(it.copyOf()).audio }.reduce(FloatArray::plus), got, 0f)
            assertEquals("agc $agc: no hop past the 10 s is asked for", 100, mic.emitted.size)
            assertTrue("agc $agc", mic.emitted.all { h -> h.all { it == 0f } })
        }
    }

    @Test
    fun `a reading cancelled or failed mid-way is cleared`() = runTest(timeout = TEST_TIMEOUT) {
        val script = List(30) { noise(HOP, 0.05, 300 + it) }
        // Cancelled: the reading in its buffer is cleared, and so is every hop it took.
        val buffer = ReadingBuffer()
        var seen: FloatArray? = null
        val reached = CompletableDeferred<Unit>()
        val mic = KeepingMic(script, hang = true)
        val job = launch {
            recordReading(openMic = { _, _ -> mic }, into = buffer) { _, s ->
                if (s >= 3f) {
                    seen = buffer.samples
                    reached.complete(Unit)
                }
            }
        }
        reached.await() // runTest's timeout is wall-clock; a withTimeout here would fire at once in virtual time
        assertTrue("it has audio before the cancel", seen!!.any { it != 0f })
        job.cancelAndJoin()
        assertTrue(seen!!.all { it == 0f })
        assertNull(buffer.samples)
        assertTrue(mic.closed)
        assertTrue(mic.emitted.all { h -> h.all { it == 0f } })

        // Failed: the same, and the failure reaches the caller.
        val buffer2 = ReadingBuffer()
        var seen2: FloatArray? = null
        assertThrows(MicCaptureException::class.java) {
            kotlinx.coroutines.runBlocking {
                recordReading(openMic = { _, _ -> KeepingMic(script, fail = MicCaptureException("lost")) }, into = buffer2) { _, _ ->
                    seen2 = buffer2.samples
                }
            }
        }
        assertTrue(seen2!!.all { it == 0f })
        assertNull(buffer2.samples)
    }

    @Test
    fun `the store keeps the voice, reads it back after a restart, and deletes it`() {
        val file = File(tmp, VoicePrintStore.FILE)
        val store = VoicePrintStore(file) { IDS }
        assertEquals(VoicePrintStore.Status.NONE, store.status())
        assertNull(store.load())
        val voice = EnrolledVoice(VoicePrint(listOf(direct(1f, -2f, 3.5f), direct(9f))), floatArrayOf(0.6f, 0.8f))
        store.save(voice)
        assertFalse("no temporary file is left", File(file.path + ".tmp").exists())
        for (s in listOf(store, VoicePrintStore(file) { IDS })) { // the cached copy and a fresh read
            assertEquals(VoicePrintStore.Status.RECORDED, s.status())
            val back = s.load()!!
            assertEquals(2, back.print.parts.size)
            assertArrayEquals(floatArrayOf(1f, -2f, 3.5f), floats(back.print.parts[0]), 0f)
            assertArrayEquals(floatArrayOf(9f), floats(back.print.parts[1]), 0f)
            assertTrue("direct buffers, for ONNX Runtime", back.print.parts.all { it.isDirect })
            assertArrayEquals(voice.embedding, back.embedding, 0f)
        }
        // Each load is a copy the caller owns: clearing one leaves the store's, and a delete leaves a loaded one.
        val held = store.load()!!
        store.load()!!.wipe()
        assertArrayEquals(voice.embedding, store.load()!!.embedding, 0f)
        assertTrue(store.delete())
        assertArrayEquals("a session's copy isn't cleared under it", voice.embedding, held.embedding, 0f)
        assertArrayEquals(floatArrayOf(1f, -2f, 3.5f), floats(held.print.parts[0]), 0f)
        assertFalse(file.exists())
        assertEquals(VoicePrintStore.Status.NONE, store.status())
        assertNull(VoicePrintStore(file) { IDS }.load())
    }

    @Test
    fun `a damaged file counts as none, and one from other models as outdated`() {
        val file = File(tmp, VoicePrintStore.FILE)
        val voice = EnrolledVoice(VoicePrint(listOf(direct(1f, 2f))), floatArrayOf(1f))
        VoicePrintStore(file) { IDS }.save(voice)
        val bytes = file.readBytes()
        bytes[bytes.size / 2] = (bytes[bytes.size / 2] + 1).toByte()
        file.writeBytes(bytes)
        assertEquals(VoicePrintStore.Status.NONE, VoicePrintStore(file) { IDS }.status())
        assertFalse("a damaged print is deleted, not left behind", file.exists())
        // Truncated (a half-written file, or one of 3 bytes): damaged too.
        for (keep in listOf(bytes.size / 2, 3)) {
            VoicePrintStore(file) { IDS }.save(voice)
            file.writeBytes(file.readBytes().copyOf(keep))
            assertEquals(VoicePrintStore.Status.NONE, VoicePrintStore(file) { IDS }.status())
            assertFalse("truncated to $keep: deleted", file.exists())
        }
        // Another format version, with a valid checksum: outdated, kept.
        VoicePrintStore(file) { IDS }.save(voice)
        val body = file.readBytes().let { it.copyOf(it.size - 8) }
        ByteBuffer.wrap(body).putInt(4, 2)
        file.writeBytes(body + ByteBuffer.allocate(8).putLong(CRC32().apply { update(body) }.value).array())
        assertEquals(VoicePrintStore.Status.OUTDATED, VoicePrintStore(file) { IDS }.status())
        assertTrue(file.exists())

        VoicePrintStore(file) { IDS.copy(print = "x7-old") }.save(voice)
        assertEquals(VoicePrintStore.Status.OUTDATED, VoicePrintStore(file) { IDS }.status())
        assertNull(VoicePrintStore(file) { IDS }.load())
        VoicePrintStore(file) { IDS.copy(check = "campplus-old") }.save(voice)
        assertEquals(VoicePrintStore.Status.OUTDATED, VoicePrintStore(file) { IDS }.status())
        assertTrue("an outdated print stays until the user deletes it", file.exists())
        VoicePrintStore(file) { IDS }.delete()
        assertFalse(file.exists())
    }

    @Test
    fun `the owner check locks to the stored print on a match and learns live otherwise`() {
        val stored = EnrolledVoice(VoicePrint(listOf(direct(7f))), unit(floatArrayOf(1f, 0f)))
        val heard = noise(5 * MIC_SAMPLE_RATE, 0.1, 4)
        val live = heard.copyOf(VoxLock.SAMPLE)
        val copies = mutableListOf<EnrolledVoice>()
        fun check(embedder: SpeakerEmbedder, threshold: Float = SpeakerCheck.THRESHOLD) =
            OwnerCheck({ stored.copy().also { copies += it } }, { embedder }, threshold)

        // cos = 0.6: the owner. The session gets the stored print (its own copy); the copy's voice ID is cleared.
        val owner = FakeEmbedder(floatArrayOf(3f, 4f))
        val c1 = check(owner)
        val p1 = c1.printFor(live, heard)!!
        assertSame(copies.last().print, p1)
        assertArrayEquals(floatArrayOf(7f), floats(p1.parts[0]), 0f)
        assertTrue(copies.last().embedding.all { it == 0f })
        assertArrayEquals("the trial is everything heard", heard, owner.inputs.single(), 0f)
        assertTrue("the speaker's voice ID is cleared", owner.returned.single().all { it == 0f })
        assertEquals(0.6f, c1.score!!, 1e-6f)
        assertTrue(c1.outcome!!.startsWith("match 0.60 "))

        // cos = 0.2: someone else. The copy is cleared, print and voice ID.
        val c2 = check(FakeEmbedder(floatArrayOf(0.2f, 0.9798f)))
        assertNull(c2.printFor(live, heard))
        assertTrue(c2.outcome!!.startsWith("other 0.20 "))
        assertTrue(floats(copies.last().print.parts[0]).all { it == 0f } && copies.last().embedding.all { it == 0f })

        // A score exactly at the threshold counts as a match; just under it doesn't.
        val t = SpeakerCheck.THRESHOLD
        val at = floatArrayOf(t, kotlin.math.sqrt(1 - t * t))
        val exact = cosine(unit(at), stored.embedding)
        val pAt = check(FakeEmbedder(at), threshold = exact).printFor(live, heard)!!
        assertArrayEquals(floatArrayOf(7f), floats(pAt.parts[0]), 0f)
        assertNull(check(FakeEmbedder(at), threshold = Math.nextUp(exact)).printFor(live, heard))

        // A check that fails, or gives a voice ID that isn't finite, learns live.
        val c3 = check(FakeEmbedder(fail = true))
        assertNull(c3.printFor(live, heard))
        assertEquals("failed", c3.outcome)
        assertNull(c3.score)
        val c4 = check(FakeEmbedder(floatArrayOf(Float.NaN, 1f)))
        assertNull(c4.printFor(live, heard))
        assertEquals("failed", c4.outcome)
        val inUse = listOf(p1, pAt)
        assertTrue("every copy is cleared but those in use", copies.filter { c -> inUse.none { it === c.print } }.all { floats(it.print.parts[0]).all { x -> x == 0f } })
        assertTrue("the prints in use are intact", inUse.all { floats(it.parts[0]).contentEquals(floatArrayOf(7f)) })
        assertArrayEquals("the stored voice itself is untouched", floatArrayOf(1f, 0f), stored.embedding, 0f)
    }

    @Test
    fun `without the check's model there is no owner check, and enrolment needs both models`() {
        VoiceEnrolment.dir = { tmp }
        assertEquals(VoicePrintStore.Status.NONE, VoiceEnrolment.status())
        assertNull(VoiceEnrolment.ownerCheckOrNull())
        // A stored voice alone isn't enough: without the check it is never used.
        VoicePrintStore(File(tmp, VoicePrintStore.FILE)) { IDS }.save(EnrolledVoice(VoicePrint(listOf(direct(1f))), floatArrayOf(1f)))
        VoiceEnrolment.dir = { tmp } // a fresh store reads the file
        assertEquals(VoicePrintStore.Status.RECORDED, VoiceEnrolment.status())
        assertNull(VoiceEnrolment.ownerCheckOrNull())
        assertSame(VoiceEnrolment.Result.NoModel, VoiceEnrolment.enrolAndStore(reading()))
        assertSame(VoiceEnrolment.Result.NoModel, VoiceEnrolment.enrolAndStore(reading(), { FakeEnrol() }, { null }))
        assertTrue(VoiceEnrolment.delete())
        assertEquals(VoicePrintStore.Status.NONE, VoiceEnrolment.status())
        assertFalse(File(tmp, VoicePrintStore.FILE).exists())
        // No store at all (before the app sets it): nothing stored, nothing to check.
        VoiceEnrolment.dir = null
        assertNull(VoiceEnrolment.stored())
        assertTrue(VoiceEnrolment.enrolAndStore(reading(), { FakeEnrol() }, { FakeEmbedder() }) is VoiceEnrolment.Result.Failed)
    }

    /** #313: since sherpa patch 0017 a damaged CAM++ file throws where it ended the process. */
    @Test
    fun `a check's model that won't load means no enrolment, and sessions learn the voice live (313)`() {
        VoiceEnrolment.dir = { tmp }
        assertSame(VoiceEnrolment.Result.Stored, VoiceEnrolment.enrolAndStore(reading(), { FakeEnrol() }, { FakeEmbedder() }))
        var loads = 0
        SpeakerCheck.load = { loads++; throw RuntimeException("SpeakerEmbeddingExtractor_newFromFile: Protobuf parsing failed") }
        SpeakerCheck.modelFile = File(tmp, "campplus-damaged.onnx")

        assertSame(VoiceEnrolment.Result.NoModel, VoiceEnrolment.enrolAndStore(reading(), { FakeEnrol() }))
        assertNull(SpeakerCheck.embedderIfLoaded())
        val check = VoiceEnrolment.ownerCheckOrNull()!!
        val heard = noise(4 * MIC_SAMPLE_RATE, 0.1, 5)
        assertNull(check.printFor(heard.copyOf(VoxLock.SAMPLE), heard))
        assertEquals("not loaded", check.outcome)
        assertEquals("the failed load is remembered, not retried per session", 1, loads)
    }

    /** #313: a model that loads but fails to run: nothing is stored. */
    @Test
    fun `a check's model that fails to run is a failed enrolment (313)`() {
        VoiceEnrolment.dir = { tmp }
        val r = VoiceEnrolment.enrolAndStore(reading(), { FakeEnrol() }, { FakeEmbedder(fail = true) })
        assertEquals(VoiceEnrolment.Result.Failed("model failed"), r)
        assertEquals(VoicePrintStore.Status.NONE, VoiceEnrolment.status())
    }

    @Test
    fun `a session's check reads the stored voice at the lock, not before the mic opens, and sees a delete`() {
        var opened = 0
        VoiceEnrolment.dir = { opened++; tmp }
        val embedder = FakeEmbedder(floatArrayOf(1f, 0f))
        SpeakerCheck.load = { embedder }
        SpeakerCheck.modelFile = File(tmp, "campplus.onnx") // a new key per test: the shared model loads it afresh
        assertSame(embedder, SpeakerCheck.embedderNow())
        val heard = noise(4 * MIC_SAMPLE_RATE, 0.1, 5)
        val live = heard.copyOf(VoxLock.SAMPLE)

        // Nothing stored: a check that has nothing to compare with, and says nothing.
        val none = VoiceEnrolment.ownerCheckOrNull()!!
        assertEquals("made before the mic opens: the store isn't touched", 0, opened)
        assertNull(none.printFor(live, heard))
        assertNull(none.outcome)
        assertTrue(embedder.inputs.isEmpty())

        // Stored after the session began: the lock sees it.
        val check = VoiceEnrolment.ownerCheckOrNull()!!
        assertSame(VoiceEnrolment.Result.Stored, VoiceEnrolment.enrolAndStore(reading(), { FakeEnrol() }, { FakeEmbedder(floatArrayOf(1f, 0f)) }))
        assertNotNullPrint(check.printFor(live, heard))
        assertTrue(check.outcome!!.startsWith("match"))

        // Deleted during a capture, before its lock: that session learns live, and the model isn't asked.
        val during = VoiceEnrolment.ownerCheckOrNull()!!
        assertTrue(VoiceEnrolment.delete())
        val asked = embedder.inputs.size
        assertNull(during.printFor(live, heard))
        assertNull(during.outcome)
        assertEquals(asked, embedder.inputs.size)

        // The check's model not loaded yet: learns live, and says so in the debug line.
        assertSame(VoiceEnrolment.Result.Stored, VoiceEnrolment.enrolAndStore(reading(), { FakeEnrol() }, { FakeEmbedder() }))
        val unloaded = OwnerCheck(VoiceEnrolment::stored, { null })
        assertNull(unloaded.printFor(live, heard))
        assertEquals("not loaded", unloaded.outcome)
    }

    private fun assertNotNullPrint(p: VoicePrint?) = assertTrue("a stored print", p != null && p.parts.isNotEmpty())

    @Test
    fun `a stray temporary file is removed at the next read and by delete, and a failed save leaves none`() {
        val file = File(tmp, VoicePrintStore.FILE)
        val tmpFile = File(file.path + ".tmp")
        val voice = EnrolledVoice(VoicePrint(listOf(direct(1f, 2f))), floatArrayOf(1f))
        // A kill between the sync and the rename: a whole print in the temporary file, no file of its own.
        tmpFile.writeBytes(ByteArray(64) { 7 })
        assertEquals(VoicePrintStore.Status.NONE, VoicePrintStore(file) { IDS }.status())
        assertFalse(tmpFile.exists())
        // The same beside an older print, which stays.
        VoicePrintStore(file) { IDS }.save(voice)
        tmpFile.writeBytes(ByteArray(64) { 7 })
        assertEquals(VoicePrintStore.Status.RECORDED, VoicePrintStore(file) { IDS }.status())
        assertFalse(tmpFile.exists())
        // delete() removes one too, even with no print.
        val store = VoicePrintStore(file) { IDS }
        assertTrue(store.delete())
        tmpFile.writeBytes(ByteArray(64) { 7 })
        assertTrue(store.delete())
        assertFalse(tmpFile.exists())
        // A save whose rename fails (the name is taken by a folder): it throws and leaves no temporary file.
        File(file, "child").apply { parentFile!!.mkdirs(); writeText("x") }
        assertThrows(IOException::class.java) { VoicePrintStore(file) { IDS }.save(voice) }
        assertFalse(tmpFile.exists())
        file.deleteRecursively()
        // A save whose write fails (the temporary name is taken by a folder): the same.
        File(tmpFile, "child").apply { parentFile!!.mkdirs(); writeText("x") }
        assertThrows(IOException::class.java) { VoicePrintStore(file) { IDS }.save(voice) }
        assertFalse(file.exists())
    }

    @Test
    fun `a read error isn't remembered, and a delete that fails says so and keeps offering Delete`() {
        val file = File(tmp, VoicePrintStore.FILE)
        val voice = EnrolledVoice(VoicePrint(listOf(direct(1f, 2f))), floatArrayOf(1f))
        VoicePrintStore(file) { IDS }.save(voice)
        val store = VoicePrintStore(file) { IDS }
        file.setReadable(false)
        try {
            assumeTrue("needs a user that file permissions apply to", !file.canRead())
            assertEquals(VoicePrintStore.Status.NONE, store.status())
        } finally {
            file.setReadable(true)
        }
        assertEquals("read again next time", VoicePrintStore.Status.RECORDED, store.status())
        assertTrue(file.exists())

        tmp.setWritable(false)
        try {
            assertFalse(store.delete())
            assertTrue(file.exists())
            assertEquals("still offered for deletion", VoicePrintStore.Status.RECORDED, store.status())
        } finally {
            tmp.setWritable(true)
        }
        assertTrue(store.delete())
        assertEquals(VoicePrintStore.Status.NONE, store.status())
    }

    @Test
    fun `a mic that won't open fails the enrolment instead of throwing`() = runTest {
        VoiceEnrolment.dir = { tmp }
        val arbiter = SessionArbiter()
        val r = VoiceEnrolment.recordAndStore(arbiter, openMic = { _, _ -> throw MicCaptureException("mic busy") })
        assertEquals(VoiceEnrolment.Result.Failed("mic busy"), r)
        assertFalse(File(tmp, VoicePrintStore.FILE).exists())
        assertNotNull("the mic is given back", arbiter.enterExclusive())
    }

    // -- ship gate G1: the stored voice names its models by their files' SHA-256 (#192) ------------------------

    private fun sha(f: File) = java.security.MessageDigest.getInstance("SHA-256").digest(f.readBytes()).joinToString("") { "%02x".format(it) }

    @Test
    fun `the stored voice names its models by their files' SHA-256, and other files read as outdated`() {
        VoiceEnrolment.modelIds = defaultIds // the real ids, from the models' files
        val x7 = File(tmp, "x7").apply { mkdirs() }
        val enroll = File(x7, VoiceIsolation.ENROLL_FILE).apply { writeBytes(Random(1).nextBytes(1_000)) }
        val chunkBytes = Random(2).nextBytes(2_000)
        val chunk = File(x7, VoiceIsolation.CHUNK_FILE).apply { writeBytes(chunkBytes) }
        val camBytes = Random(3).nextBytes(1_500)
        val cam = File(tmp, "campplus.onnx").apply { writeBytes(camBytes) }
        val storeDir = File(tmp, "store").apply { mkdirs() }
        val file = File(storeDir, VoicePrintStore.FILE)
        VoiceEnrolment.dir = { storeDir }
        fun enrolNow() = VoiceEnrolment.enrolAndStore(reading(), { FakeEnrol() }, { FakeEmbedder() })
        val status = VoiceEnrolment::status

        // Without the models there is nothing to name a voice by: it can't be stored.
        assertNull(VoiceEnrolment.modelIds())
        assertTrue(enrolNow() is VoiceEnrolment.Result.Failed)
        assertFalse(file.exists())

        // Through the debug knobs: the files themselves, hashed.
        VoiceIsolation.modelDir = x7
        SpeakerCheck.modelFile = cam
        val ids = VoiceEnrolment.modelIds()!!
        assertEquals("${sha(enroll)}+${sha(chunk)}", ids.print)
        assertEquals(sha(cam), ids.check)
        assertSame(VoiceEnrolment.Result.Stored, enrolNow())
        assertEquals(VoicePrintStore.Status.RECORDED, status())

        // Another x7 export (here its chunk graph): outdated, never used, kept for the user to delete.
        chunk.writeBytes(Random(4).nextBytes(2_100))
        assertEquals(VoicePrintStore.Status.OUTDATED, status())
        assertNull(VoiceEnrolment.stored())
        assertTrue(file.exists())
        chunk.writeBytes(chunkBytes)
        assertEquals("the same files again", VoicePrintStore.Status.RECORDED, status())
        // Another CAM++: the same.
        cam.writeBytes(Random(5).nextBytes(1_600))
        assertEquals(VoicePrintStore.Status.OUTDATED, status())
        cam.writeBytes(camBytes)
        assertEquals(VoicePrintStore.Status.RECORDED, status())

        // The pack's install of the same bytes (the catalog's verified hashes): the same ids, so still recorded.
        VoiceIsolation.modelDir = null
        SpeakerCheck.modelFile = null
        VoiceIsolation.source.installed = ModelSource.Installed(x7, listOf(sha(enroll), sha(chunk)))
        SpeakerCheck.source.installed = ModelSource.Installed(cam, listOf(sha(cam).uppercase()))
        assertEquals(ids, VoiceEnrolment.modelIds())
        assertEquals(VoicePrintStore.Status.RECORDED, status())
        assertNotNull(VoiceEnrolment.stored())
        // A catalog with another CAM++ (a new model): outdated.
        SpeakerCheck.source.installed = ModelSource.Installed(cam, listOf("0".repeat(64)))
        assertEquals(VoicePrintStore.Status.OUTDATED, status())
        // A model gone (uninstalled): outdated too, still offered for deletion; nothing to load.
        SpeakerCheck.source.installed = null
        assertEquals(VoicePrintStore.Status.OUTDATED, status())
        assertNull(VoiceEnrolment.stored())
        assertTrue(file.exists())

        // A file from #189, named by the old labels: outdated with any real model.
        SpeakerCheck.source.installed = ModelSource.Installed(cam, listOf(sha(cam)))
        VoicePrintStore(file) { VoicePrintStore.ModelIds("x7-longcall-5fe7d0f2", "campplus-voxceleb-98daf9bc") }
            .save(EnrolledVoice(VoicePrint(listOf(direct(1f))), floatArrayOf(1f)))
        assertEquals(VoicePrintStore.Status.OUTDATED, VoicePrintStore(file) { VoiceEnrolment.modelIds() }.status())
        assertTrue(VoiceEnrolment.delete())
        assertEquals(VoicePrintStore.Status.NONE, status())
    }

    @Test
    fun `a model file that can't be read gives no id, so nothing is stored for it`() {
        VoiceEnrolment.modelIds = defaultIds
        VoiceIsolation.modelDir = File(tmp, "missing")
        SpeakerCheck.modelFile = File(tmp, "campplus.onnx").apply { writeBytes(Random(6).nextBytes(100)) }
        assertNull(VoiceIsolation.modelId())
        assertNull(VoiceEnrolment.modelIds())
    }

    // -- ship gate G3: enrolment and sessions never share the mic; the reading has a timeout (#192) ------------

    @Test
    fun `enrolment records only while no session has the mic, and turns every session away while it records`() = runTest(timeout = TEST_TIMEOUT) {
        VoiceEnrolment.dir = { tmp }
        val arbiter = SessionArbiter()
        var opened = 0
        val script = List(110) { noise(HOP, 0.05, 400 + it) }
        // The user's own session, then another app's: busy at once, and the mic is never opened.
        for (preemptible in listOf(false, true)) {
            val slot = arbiter.enter(preemptible)!!
            assertSame("preemptible $preemptible", VoiceEnrolment.Result.Busy, VoiceEnrolment.recordAndStore(arbiter, openMic = { _, _ -> opened++; FakeMic(script) }))
            assertFalse("another app's session isn't pre-empted", slot.preempted)
            arbiter.leave(slot)
        }
        assertEquals(0, opened)

        // While it records: the user's session, another app's and a second enrolment are all turned away.
        val turnedAway = mutableListOf<Boolean>()
        val r = VoiceEnrolment.recordAndStore(arbiter, openMic = { _, _ -> opened++; FakeMic(script) }) { _, _ ->
            if (turnedAway.isEmpty()) {
                turnedAway += arbiter.enter(false) == null
                turnedAway += arbiter.enter(true) == null
                turnedAway += arbiter.enterExclusive() == null
            }
        }
        assertEquals(listOf(true, true, true), turnedAway)
        assertEquals(1, opened)
        assertSame("no x7 on this phone", VoiceEnrolment.Result.NoModel, r)
        // Afterwards the mic is free for sessions again.
        arbiter.leave(arbiter.enter(false)!!)
        arbiter.leave(arbiter.enter(true)!!)
    }

    /** A mic that sends [script], then nothing until it is closed; then it ends, or throws as a read cut off by close() can. */
    private class StallingMic(private val script: List<FloatArray>, private val throwOnClose: Boolean = false) : MicCapture {
        private val closedSignal = CompletableDeferred<Unit>()
        val closed: Boolean get() = closedSignal.isCompleted

        override val hops: Flow<FloatArray> = flow {
            for (hop in script) emit(hop.copyOf())
            closedSignal.await()
            if (throwOnClose) throw MicCaptureException("read failed: closed")
        }

        override fun close() {
            closedSignal.complete(Unit)
        }
    }

    @Test
    fun `a mic that stops sending audio ends the reading at the timeout, closed and cleared`() = runTest(timeout = TEST_TIMEOUT) {
        for (throwOnClose in listOf(false, true)) {
            val mic = StallingMic(List(20) { noise(HOP, 0.05, 500 + it) }, throwOnClose)
            val buffer = ReadingBuffer()
            var seen: FloatArray? = null
            val t0 = System.nanoTime()
            val e = runCatching {
                recordReading(openMic = { _, _ -> mic }, timeoutMs = 300, into = buffer) { _, _ -> seen = buffer.samples }
            }.exceptionOrNull()
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("throwOnClose $throwOnClose: $e", e is MicCaptureException)
            assertEquals(READING_TIMED_OUT, e!!.message)
            assertTrue("waited for the timeout ($ms ms)", ms >= 300)
            assertTrue(mic.closed)
            assertNull(buffer.samples)
            assertTrue("what it had heard is cleared", seen!!.all { it == 0f })
        }
        // Through recordAndStore: a failure the screen can show, and the mic given back.
        VoiceEnrolment.dir = { tmp }
        val arbiter = SessionArbiter()
        val r = VoiceEnrolment.recordAndStore(arbiter, openMic = { _, _ -> StallingMic(emptyList()) }, timeoutMs = 200)
        assertEquals(VoiceEnrolment.Result.Failed(READING_TIMED_OUT), r)
        arbiter.leave(arbiter.enter(false)!!)
        assertEquals(15_000L, VoiceEnrolment.READING_TIMEOUT_MS)
    }

    @Test
    fun `cosine and unit length`() {
        assertEquals(1f, cosine(floatArrayOf(1f, 2f), floatArrayOf(2f, 4f)), 1e-6f)
        assertEquals(0f, cosine(floatArrayOf(1f, 0f), floatArrayOf(0f, 3f)), 1e-6f)
        assertEquals(0f, cosine(floatArrayOf(0f, 0f), floatArrayOf(0f, 3f)), 0f)
        assertArrayEquals(floatArrayOf(0f, 0f), unit(floatArrayOf(0f, 0f)), 0f)
    }

    private companion object {
        fun direct(vararg v: Float): FloatBuffer =
            java.nio.ByteBuffer.allocateDirect(v.size * 4).order(java.nio.ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(v)
                rewind()
            }

        fun floats(b: FloatBuffer): FloatArray = b.duplicate().let { d -> d.rewind(); FloatArray(d.remaining()) { d.get() } }
    }
}

/** Model ids for the tests' stand-in models, which have no files ([VoiceEnrolment.modelIds]). */
private val IDS = VoicePrintStore.ModelIds("x7-test", "campplus-test")
