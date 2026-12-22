package app.marmalade.stt.speech

/*
 * Data flow of one listening session (ported from the Marmalade client's
 * WhisperStreamingEngine; ARCHITECTURE.md "Stage-1 pipeline"):
 *
 *   MicCapture.hops (100 ms, Dispatchers.IO, producer coroutine; from the
 *   engine, an EarlyMic: the hops kept while the model loaded come first)
 *     -> AudioPreprocessor (100 Hz high-pass, in place)
 *     -> SoftAgc (on a copy), only when the platform AGC isn't running
 *     -> VoiceIsolator, only with SessionOptions.voiceIsolation beside DF3 (#188; off until the model ships)
 *     -> Df3Denoiser, only with SessionOptions.noiseReduction (#169; off until the model ships)
 *     -> SttEvent.Level (dBFS of the hop after gain, sent straight from the
 *        producer so the meter keeps moving while Whisper decodes)
 *     -> Channel.UNLIMITED of MicHop (the hop after gain, and before it;
 *        a caller's stream, not live: NON_LIVE_QUEUED_HOPS, #90); 30 s
 *        behind, the mic stops (SttEvent.TooFarBehind, #154)
 *   consumer coroutine (Dispatchers.Default):
 *     -> UtteranceBuffer (this utterance's audio, plus PREROLL_SAMPLES before
 *        it) and PreGainAudio (the same audio before gain, for nearSilent)
 *     -> SpeechVad in 512-sample windows
 *          onset: SttEvent.SpeechStarted; the utterance starts 0.6 s earlier
 *     -> VAD segment complete: SttEvent.SpeechEnded (#124), transcribe the
 *        pre-roll + the VAD's segment,
 *        then reset the buffer for the next utterance; FinishedUtterances
 *        decides per end mode (#43):
 *          Pause:      SttEvent.Final(text, nearSilent)
 *          Tap stop:   keep it (unless the surface's check drops it as a
 *                      phantom, #158), SttEvent.Partial(all kept utterances)
 *          End word:   as Tap stop, or on an end word standing alone,
 *                      SttEvent.Final(kept + text before it, endWord = true)
 *        Smart Turn instead: the segment only proposes the end of the turn
 *        (SmartTurnGate; the VAD's min silence and the gate's numbers come
 *        from the Patience setting, Normal: 1.2 s). The turn's audio stays in
 *        the buffer; the model scores its last 8 s (trailing silence
 *        included) now and after every further 0.5 s of silence, up to the
 *        patience's ceiling (Normal: 2.5 s). Complete: SttEvent.SpeechEnded,
 *        then transcribe the whole turn once, SttEvent.Final. Speech first: the
 *        turn goes on. A turn reaching 28 s ends at its last segment.
 *     -> an utterance (or a turn with no segment closed yet) still going at
 *        the cap (28 s plus the pre-roll, #48, UtteranceCap; 21 s for Whisper
 *        in Hindi, #54) is cut at its quietest window in the last 1.5 s:
 *        that part is decoded and handled like a segment (End word holds it
 *        until the utterance's real end), and the rest goes on as the next
 *        one. Silero's own 28 s limit only makes it eager to end the
 *        segment, so it can run longer.
 *     -> otherwise, during speech (livePartials), at most every 200 ms and
 *        never sooner than the last partial took: transcribe the utterance
 *        (its last few seconds once it is long; #201: as many as the phone
 *        decodes in the engine's budget, PartialPace) -> PartialStabilizer
 *        (stable words, then the latest tail) -> SttEvent.Partial
 *        (trailing punctuation stripped)
 *   stop(), or the capture ending (the session's SessionStop closes the mic, and
 *   its EarlyMic ends once the audio kept during the load has been read), or
 *   the backlog's cap (micSession closes the mic)
 *     -> producer ends the channel -> consumer drains it, flushes the
 *     VAD so the speech in progress becomes a segment and is transcribed the
 *     same way (a Smart Turn in progress ends), emits the kept utterances as
 *     one Final, or NoSpeech if the session transcribed nothing.
 *
 * Audio lives only in memory: the buffer holds at most the utterance in
 * progress (cut at the session's decode cap, UtteranceCap; a Smart Turn is
 * split at its last segment once it reaches that cap less the pre-roll) and
 * is dropped when the flow ends.
 */

import android.util.Log
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch

/**
 * One listening session: simulated streaming recognition from an offline
 * transcriber (Whisper, Parakeet, Canary, Qwen3-ASR) segmented by a VAD
 * (Silero). Pure JVM apart from logging; [SherpaSttEngine] supplies the
 * sherpa-backed pieces. [OnlineSession] is the true-streaming counterpart.
 *
 * Create one per listen and collect [run] once. The session doesn't own
 * [transcriber] or [vad] (it calls [SpeechVad.reset] at the start and never
 * releases either). It does own the mic, which it always closes when the
 * flow ends.
 *
 * Events follow the [SttEvent] contract. Details specific to this engine:
 * - [SttEvent.Level] comes once per 100 ms mic hop. It is sent with
 *   `trySend`, so a collector that falls far behind loses levels rather than
 *   stalling the mic.
 * - [SttEvent.SpeechStarted] comes at each utterance onset, so more than once
 *   per session when the user pauses between utterances.
 * - [SttEvent.Partial] text has Whisper's trailing punctuation removed with
 *   [stripTrailingPunctuation]. Whisper punctuates every chunk as if it were
 *   a finished sentence, so the full stop would flicker. With utterances kept
 *   (Tap stop, End word) only the utterance in progress is stripped; kept
 *   ones keep theirs.
 *   [SttEvent.Final] text is never stripped.
 * - Live partials of the utterance in progress go through a
 *   [PartialStabilizer] (#28): words two partials in a row agreed on stay
 *   as they are until the Final, and a repeat at the end is cut to one copy.
 * - [SttEvent.Final.nearSilent] and [SttEvent.Final.silent] are
 *   [NearSilence.quiet] of the RMS of the utterance's VAD segment (the quiet
 *   pre-roll is left out), measured before [SoftAgc]'s gain. A Final that
 *   joins utterances (Tap stop, End word, a Smart Turn's segments) is only as
 *   quiet as its loudest one.
 * - Partials never delay a Final: a segment the VAD has closed is decoded
 *   before any partial. A partial decode can't be interrupted, so partials
 *   are spaced at least as far apart as the last one took (a slow model
 *   spends at most half its time on them) and decode at most
 *   [PARTIAL_WINDOW_SAMPLES] of audio: once the utterance is longer, the
 *   audio up to a quiet point near its end is transcribed once and its text
 *   kept, and later partials decode only what follows. The Final still
 *   decodes the whole utterance. With a [partialBudgetMs] (#201) that window
 *   is what this phone decodes in the budget, partials pause while even
 *   4 s of audio would take longer ([PartialPace]), and none starts while the
 *   audio has been quiet since the last shown one began ([PARTIAL_QUIET_DROP_DB]).
 * - While the session is behind the mic ([LagMonitor], #30) it skips partials
 *   until it has caught up, so a slow device gets its Finals on time rather
 *   than ever later partials. [SttEvent.CatchingUp] and [SttEvent.TooSlow]
 *   report it.
 * - [SttEvent.Error]: [SttErrorKind.MIC] if the mic can't be opened or fails
 *   mid-session, [SttErrorKind.RECOGNITION] if decoding throws. It is always
 *   the last event, after a Final of what was heard before it (#284).
 *   Cancelling the collector emits nothing, and stops a decode in progress
 *   at its next decoder step (#49: Whisper, Qwen3-ASR and
 *   Canary; [OfflineTranscriber.cancel]) or inside its encoder run (#54), so
 *   the engine is free again about as soon as the flow is.
 *
 * @param options the end-of-dictation mode ([SessionOptions.effectiveEnd]),
 *   its end words and turn detector. The VAD's minimum silence is the
 *   engine's business ([SessionOptions.vadMinSilenceSeconds]).
 * @param openMic mic factory, called with (hop size, attach the platform
 *   noise suppressor: not with [SessionOptions.noiseReduction]).
 * @param livePartials re-decode the utterance in progress as it grows. Off
 *   for models too slow for that: then the only [SttEvent.Partial]s are the
 *   kept utterances of Tap stop and End word.
 * @param nowMs monotonic clock for the partial cadence (tests inject one).
 * @param catchUp skip partials while behind the mic. Only tests whose mic
 *   delivers a long script at once (so it is "behind" from the start) turn
 *   it off; the lag events come either way.
 * @param maxDecodeSamples the most audio one decode gets
 *   ([UtteranceCap.maxDecodeSamples]: shorter for Whisper in Hindi, #54). An
 *   utterance is cut at it, and a Smart Turn ends at its last segment once it
 *   is this long less the pre-roll.
 * @param isPreSpeechPhantom whether a text is what the engine writes for the
 *   noise before speech, dropped when more speech follows
 *   ([FinishedUtterances], [app.marmalade.stt.install.SttEngineDescriptor.isPreSpeechPhantom]).
 * @param earlyVad a second VAD with a shorter minimum silence ([EarlyVad],
 *   #91): when it ends the utterance, the audio the Final would
 *   decode if [vad] ended it there is decoded at once, and that text is the
 *   Final when [vad] ends the same range. No partials until speech resumes.
 * @param trimAtStop with [earlyVad]: a stop in that silence sends the
 *   speculative text (the speech without the silence up to the stop).
 * @param partialAtOnset decode the first partial at the onset, not
 *   [PARTIAL_INTERVAL_MS] later.
 *   [trimAtStop] and [partialAtOnset] are off here; the app's engines pass
 *   [SpeedKnobs]' values (#91).
 * @param verifySpeculation also decode a speculated Final the usual way and
 *   log whether the texts match (measurement only: it costs the decode the
 *   speculation saved).
 * @param partialPace this engine's measured decode speed (#201): every
 *   decode of the session is recorded in it.
 * @param partialBudgetMs with [partialPace], how long one partial may take
 *   on this phone: partials decode at most the audio that fits it
 *   ([PartialPace.windowSamples]) instead of [PARTIAL_WINDOW_SAMPLES], and
 *   none while even the shortest window doesn't ([PartialPace.tooSlow]). 0:
 *   the fixed window.
 */
class StreamingSession(
    private val transcriber: OfflineTranscriber,
    private val vad: SpeechVad,
    private val options: SessionOptions,
    private val openMic: (hopSamples: Int, platformNs: Boolean) -> MicCapture,
    private val livePartials: Boolean = true,
    private val nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
    private val catchUp: Boolean = true,
    private val maxDecodeSamples: Int = UtteranceCap.MAX_DECODE_SAMPLES,
    private val isPreSpeechPhantom: (String) -> Boolean = { false },
    private val earlyVad: SpeechVad? = null,
    private val trimAtStop: Boolean = false,
    private val partialAtOnset: Boolean = false,
    private val verifySpeculation: Boolean = false,
    private val partialPace: PartialPace? = null,
    private val partialBudgetMs: Long = 0L,
) : ListeningSession {

    companion object {
        /** Silero's analysis window at 16 kHz (32 ms). */
        const val VAD_WINDOW_SIZE = 512
        internal const val MIC_HOP_SAMPLES = 1_600 // 100 ms

        /**
         * Audio kept before the VAD's onset (0.6 s), prepended to each
         * utterance. Silero detects speech about 0.3 s after its segment
         * starts, and at mic open (cold model state) its segment itself
         * starts up to 0.3 s into the first word. The #15 host benchmark
         * picked 0.6 s: it recovers a first word spoken as the mic opens as
         * well as 0.8-1 s does, while longer leading silence made Parakeet
         * return nothing for some abrupt onsets. With the 28 s utterance cap
         * this stays inside Whisper's ~29.5 s.
         */
        internal const val PREROLL_SAMPLES = 9_600

        /** Shortest gap between two partials; a slow decode makes it longer (see [consume]). */
        internal const val PARTIAL_INTERVAL_MS = 200L

        /**
         * Most audio one partial decodes (6 s). Every partial re-decodes its
         * audio from the start, and a decode can't be interrupted, so a
         * partial running when the VAD closes the segment delays the Final
         * by up to its whole decode. Without a cap, a 22 s utterance on the
         * Pixel 8a (2 threads) re-decoded ~6 s per partial and its Final
         * came 14.7 s after the speech ended (#11, #20). 6 s was the best of
         * 6/8/10 in the #20 latency simulation (`tools/asr-bench`
         * `latency.py`).
         */
        internal const val PARTIAL_WINDOW_SAMPLES = 96_000

        /**
         * Where a long utterance's partial audio is cut: the quietest VAD
         * window between 2.5 s and 0.5 s before the end, most likely a gap
         * between words, so neither side decodes half a word.
         */
        internal const val PARTIAL_CUT_FROM_END = 40_000
        internal const val PARTIAL_CUT_TO_END = 8_000

        /**
         * #201, sessions with a partial budget: no partial while every hop since the last shown one
         * began is this far (dB, before gain) below the loudest hop of the last
         * [PARTIAL_QUIET_REFERENCE_HOPS]: a pause or the silence after the speech. Speech within an
         * utterance stays well inside it; in a room too noisy for the drop, partials run as before.
         */
        internal const val PARTIAL_QUIET_DROP_DB = 30f

        /** The quiet check's reference (3 s): long enough to span any pause the VAD keeps in an utterance, short enough that one loud bump on the phone ages out. */
        internal const val PARTIAL_QUIET_REFERENCE_HOPS = 30

        /**
         * The longest Smart Turn (28 s, as Silero caps an utterance:
         * [MAX_UTTERANCE_SECONDS]) under the default decode cap. Of the
         * sessions only [OnlineSession] reads it: a turn that has lasted this long ends at
         * its next segment end. This session's own limit is [maxTurnSamples]
         * (the same 28 s by default, shorter under a shorter decode cap): a
         * turn that grows past it ends at its last segment boundary, and with
         * the pre-roll stays inside Whisper's ~29.5 s.
         */
        internal val MAX_TURN_SAMPLES = (MAX_UTTERANCE_SECONDS * MIC_SAMPLE_RATE).toInt()

        /** Latency numbers (never audio or text), for on-device measurement. */
        const val TIMING_TAG = "SttTiming"
    }

    /** The longest Smart Turn decoded as one Final: this session's decode cap less the pre-roll. */
    private val maxTurnSamples = maxDecodeSamples - PREROLL_SAMPLES

    @Volatile
    private var stopRequested = false
    private val collected = AtomicBoolean(false)

    /** The collector went away mid-session (#49): no decode starts after this. */
    @Volatile
    private var cancelled = false

    /** The most audio [PreGainAudio] held at once, in samples; set when the session ends (tests). */
    @Volatile
    internal var preGainPeak = 0
        private set

    /** The most audio [UtteranceBuffer] held at once, in samples; set when the session ends (tests, #152). */
    @Volatile
    internal var bufferPeak = 0
        private set

    /**
     * Finish: stop reading the mic, transcribe what was heard, then end the
     * flow. Safe from any thread, and before [run] is collected (the session
     * then ends right after [SttEvent.Ready]).
     */
    override fun stop() {
        stopRequested = true
    }

    /** The session's events. Cold; collect it once. */
    override fun run(): Flow<SttEvent> {
        check(collected.compareAndSet(false, true)) { "A StreamingSession can be collected only once" }
        val texts = FinishedUtterances(options.effectiveEnd, options.endWords, isPreSpeechPhantom, options.isPhantom)
        return micSession(
            openMic,
            { stopRequested },
            onStart = { vad.reset(); earlyVad?.reset() },
            noiseReduction = options.noiseReduction,
            voiceIsolation = options.voiceIsolation,
            ended = texts::ended,
        ) { hops, captured, lag ->
            // A native decode doesn't see coroutine cancellation: without
            // this, a cancelled session would hold the engine until its
            // decode ended (a runaway Whisper decode: up to 224 steps, #49).
            // This child is cancelled with the flow, on another thread, and
            // stops the decode at its next step.
            val consumed = AtomicBoolean(false)
            val canceller = launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    awaitCancellation()
                } finally {
                    if (!consumed.get()) {
                        cancelled = true
                        transcriber.cancel()
                    }
                }
            }
            try {
                consume(hops, captured, lag, texts)
            } finally {
                consumed.set(true)
                canceller.cancel()
            }
        }
    }

    /** The consumer: VAD segmentation and offline decoding. Returns when [hops] is closed. */
    private suspend fun ProducerScope<SttEvent>.consume(
        hops: ReceiveChannel<MicHop>,
        captured: () -> Int,
        lag: LagMonitor,
        texts: FinishedUtterances,
    ) {
        val mode = options.effectiveEnd
        // Smart Turn only: segments propose the end of a turn, the gate decides.
        val gate = options.turnDetector?.takeIf { mode == EndOfDictation.SMART_TURN }
            ?.let { SmartTurnGate(options.patience, options.fallbackSilenceSamples, it) }
        val buffer = UtteranceBuffer()
        val preGain = PreGainAudio()
        var isSpeechStarted = false
        val turn = TurnState()
        val partials = PartialState()
        var lastPartialAt = nowMs()
        var lastPartialMs = 0L // how long the last partial's decode took
        var onsetAt = lastPartialAt
        var partialSinceOnset = false
        // Where the last forced cut was (#48), counted like VadSegment.start:
        // the segment in progress before it has been decoded.
        var cutAt = 0
        // The next segment the VAD closes is the one that was cut: only its
        // rest after cutAt is still to decode. Any later one is a new segment
        // (even one starting a little before cutAt) and gets the usual pre-roll.
        var restPending = false
        // The loudest window before that cut, before SoftAgc: a rest far below it isn't speech (#77).
        var cutDb = 0f
        val stats = SessionStats()
        // #91: the Final's audio decoded when the early VAD ended the utterance,
        // as [from, to) counted like VadSegment.start, and its text.
        var speculation: Speculation? = null
        var earlySilence = false // the early VAD ended the utterance: no partials until speech again
        val budgeted = partialPace != null && partialBudgetMs > 0
        // #201: too slow for the budget (an earlier session of this engine may have found it so).
        var partialsPaused = budgeted && partialPace!!.tooSlow(partialBudgetMs)
        // #201, budgeted only: the levels (before gain) of the utterance's last hops, and the loudest hop
        // since the last shown partial began.
        val recentHopDb = ArrayDeque<Float>()
        var loudSincePartialDb = NearSilence.FLOOR_DB

        /** #201: a decode that started at [startMs] took until now for [samples] of audio. */
        fun paced(startMs: Long, samples: Int) {
            val pace = partialPace ?: return
            if (cancelled) return // the decode may have stopped early (#49): not a measurement
            pace.record(nowMs() - startMs, samples)
            if (budgeted && pace.tooSlow(partialBudgetMs) != partialsPaused) {
                partialsPaused = !partialsPaused
                Log.d(
                    TIMING_TAG,
                    "partials ${if (partialsPaused) "paused" else "resumed"}: ${pace.msPerSecond} ms per s of audio, " +
                        "budget $partialBudgetMs ms",
                )
            }
        }

        /**
         * [speechEnd]: where the decoded speech ends, counted like
         * [VadSegment.start], so the log can split end of speech to Final
         * into the wait for the end (the VAD's silence, Smart Turn, a stop)
         * and the backlog behind the mic, then this decode.
         */
        fun decodeFinal(audio: FloatArray, speechEnd: Int, from: Int = -1): String {
            val micPast = samplesMs(captured() * MIC_HOP_SAMPLES - speechEnd)
            val spec = speculation
            speculation = null
            earlySilence = false
            if (spec != null && spec.from == from && spec.to == speechEnd) {
                Log.d(
                    TIMING_TAG,
                    "final decode 0 ms for ${audio.size * 1000L / MIC_SAMPLE_RATE} ms of audio (speculative, decoded ${spec.decodeMs} ms " +
                        "${samplesMs(spec.decodedAt - speechEnd)} ms after the speech's end); " +
                        "at its start the VAD was ${samplesMs(buffer.fed - speechEnd)} ms past the speech's end, the mic $micPast ms",
                )
                if (verifySpeculation) {
                    val again = transcribe(audio)
                    Log.d(TIMING_TAG, "speculation parity: ${if (again == spec.text) "same" else "DIFFERENT"}")
                }
                return spec.text
            }
            if (spec != null) Log.d(TIMING_TAG, "speculation missed: ${spec.from}..${spec.to} against $from..$speechEnd")
            val decodeStart = nowMs()
            val text = transcribe(audio)
            paced(decodeStart, audio.size)
            // The VAD closes a segment after its minimum silence, so end of
            // speech to Final = that pause (+ Smart Turn's wait) + this decode.
            Log.d(
                TIMING_TAG,
                "final decode ${nowMs() - decodeStart} ms for ${audio.size * 1000L / MIC_SAMPLE_RATE} ms of audio; " +
                    "at its start the VAD was ${samplesMs(buffer.fed - speechEnd)} ms past the speech's end, the mic $micPast ms",
            )
            return text
        }

        /**
         * Smart Turn: the turn ends at its last segment. Decode it once, from
         * its pre-roll to that segment's end, and send it; then the buffer
         * starts at [next] and the turn's segments are forgotten.
         */
        suspend fun finishTurn(next: Int) {
            val start = buffer.speechStart
            val length = turn.end - start
            // A turn that is only a cut segment's rest is decoded only if it holds speech.
            if (length > 0 && (!turn.restOnly || UtteranceCap.restHasSpeech(length, turn.quiet.nearSilent, turn.levelDb, cutDb))) {
                val audio = buffer.copyRange(start, turn.end)
                sendAll(texts.finished(decodeFinal(audio, buffer.toStream(turn.end), buffer.toStream(start)), turn.quiet))
            }
            buffer.dropFirst(next)
            turn.reset()
        }

        /** Smart Turn: the turn is over. As after an utterance, samples the VAD hasn't seen yet are kept. */
        suspend fun endTurn() {
            send(SttEvent.SpeechEnded)
            finishTurn(next = buffer.offset)
            turn.open = false
        }

        /** Handle the VAD's completed segments. [atStop]: flushed by stop, so the session is ending. */
        suspend fun drainSegments(atStop: Boolean) {
            while (!vad.empty()) {
                val segment = vad.front()
                val segmentStart = buffer.toIndex(segment.start)
                // The cut segment's audio before the cut was decoded then (in buffer, it ends there).
                val segmentEnd = (segmentStart + segment.samples.size).coerceAtLeast(0)
                val isRest = restPending
                restPending = false
                // The cut segment: only its rest after the cut is still to judge and decode.
                val restFrom = if (isRest) (cutAt - segment.start).coerceIn(0, segment.samples.size) else 0
                val rest = segment.samples.size - restFrom
                val quiet = judgeQuiet(preGain.rmsDb(segment.start + restFrom, rest), rest)
                val restDb = preGain.loudestWindowDb(segment.start + restFrom, rest)
                isSpeechStarted = false

                if (gate != null) {
                    vad.pop()
                    // A closed segment only proposes the end of the turn; it isn't decoded yet.
                    if (!turn.open) {
                        // (Silero reports speech before it closes a segment; this is for safety.)
                        turn.open = true
                        gate.start(buffer.copyRange(buffer.speechStart, buffer.offset))
                    }
                    if (turn.end < 0) buffer.speechStart = minOf(buffer.speechStart, segmentStart.coerceAtLeast(0))
                    if (!isRest) turn.restOnly = false
                    turn.end = segmentEnd
                    turn.quiet = turn.quiet and quiet
                    turn.levelDb = maxOf(turn.levelDb, restDb)
                    val ended = atStop || turn.end - buffer.speechStart >= maxTurnSamples ||
                        gate.propose(trailingSilence = buffer.offset - segmentEnd)
                    if (ended) endTurn()
                    continue
                }

                send(SttEvent.SpeechEnded)
                // Final text comes from the VAD's own segment (its end is
                // trimmed to the speech), with the pre-roll in front of it.
                // The cut segment: its rest, if that holds speech.
                val text = when {
                    !isRest -> {
                        val audio = capped(withPreroll(buffer.samples, buffer.speechStart, segmentStart, segment.samples))
                        val end = segment.start + segment.samples.size
                        val spec = speculation
                        if (atStop && trimAtStop && earlySilence && spec != null && spec.from == end - audio.size &&
                            preGain.rmsDb(spec.to, buffer.fed - spec.to) < NearSilence.THRESHOLD_DB
                        ) {
                            // Stopped in the early VAD's silence, and nothing but near-silence
                            // came since: the speech without the silence up to the stop.
                            decodeFinal(audio, spec.to, spec.from)
                        } else {
                            decodeFinal(audio, end, end - audio.size)
                        }
                    }
                    UtteranceCap.restHasSpeech(rest, quiet.nearSilent, restDb, cutDb) ->
                        decodeFinal(segment.samples.copyOfRange(restFrom, segment.samples.size), segment.start + segment.samples.size)
                    else -> ""
                }
                vad.pop()

                // Per-utterance reset: the next utterance's buffer starts
                // empty, which keeps each decode inside Whisper's 30 s window.
                // Samples the VAD hasn't seen yet are kept.
                buffer.dropFirst(buffer.offset)

                sendAll(texts.finished(text, quiet, atStop))
            }
        }

        /**
         * The utterance (or a Smart Turn with no segment closed yet) is at
         * the cap: decode it up to a quiet point near its end and handle that
         * as a finished utterance; the rest goes on as the next one (#48).
         */
        suspend fun cutAtCap() {
            val cut = UtteranceCap.cutPoint(buffer.samples, buffer.offset)
            val start = buffer.speechStart
            val length = cut - start
            val quiet = judgeQuiet(preGain.rmsDb(buffer.toStream(start), length), length)
            sendAll(texts.cut(decodeFinal(buffer.copyRange(start, cut), buffer.toStream(cut)), quiet))
            cutAt = buffer.toStream(cut)
            cutDb = preGain.loudestWindowDb(cutAt - UtteranceCap.CUT_SEARCH_SAMPLES, UtteranceCap.CUT_SEARCH_SAMPLES)
            restPending = true
            buffer.dropFirst(cut)
            preGain.dropBefore(cutAt - PreGainAudio.LOOKBACK_SAMPLES)
            partials.reset()
            if (gate != null) {
                turn.reset()
                turn.fromCut = true
                turn.restOnly = true
                gate.start(buffer.copyRange(0, buffer.offset))
            }
        }

        /**
         * #91: the early VAD ended the utterance while [vad] still holds it.
         * Decode now what [vad]'s Final will decode if it ends at the same
         * sample (see decodeFinal), so its wait for more silence hides this
         * decode. Not after a forced cut (that Final decodes only a rest).
         */
        fun speculate() {
            val early = earlyVad ?: return
            while (!early.empty()) {
                val segment = early.front()
                early.pop()
                val end = segment.start + segment.samples.size
                val endInBuffer = buffer.toIndex(end)
                if (!(isSpeechStarted || turn.open) || restPending || turn.fromCut || endInBuffer > buffer.offset) continue
                val from: Int
                val audio: FloatArray
                if (gate != null) {
                    // A turn decodes from its start (the first segment may reach before the pre-roll).
                    val start = if (turn.end < 0) minOf(buffer.speechStart, buffer.toIndex(segment.start).coerceAtLeast(0)) else buffer.speechStart
                    if (endInBuffer <= start) continue
                    from = buffer.toStream(start)
                    audio = buffer.copyRange(start, endInBuffer)
                } else {
                    val segmentStart = buffer.toIndex(segment.start)
                    if (segmentStart < 0) continue // reaches back past the buffer: leave it to the Final
                    audio = capped(withPreroll(buffer.samples, buffer.speechStart, segmentStart, buffer.copyRange(segmentStart, endInBuffer)))
                    from = end - audio.size
                }
                val decodeStart = nowMs()
                val text = transcribe(audio)
                paced(decodeStart, audio.size)
                speculation = Speculation(from, end, text, nowMs() - decodeStart, captured() * MIC_HOP_SAMPLES)
                earlySilence = true
                Log.d(TIMING_TAG, "speculative decode ${nowMs() - decodeStart} ms for ${samplesMs(audio.size)} ms of audio")
            }
        }

        /** Decode the utterance in progress (or, once it is long, commit its older part) and show it. */
        suspend fun partial() {
            val decodeStart = nowMs()
            val end = buffer.offset
            val window = if (budgeted) partialPace!!.windowSamples(partialBudgetMs) else PARTIAL_WINDOW_SAMPLES
            if (end - partials.from > window) {
                // Too long to re-decode: transcribe up to a quiet point once and keep that text.
                // With a budget, that piece fits the window too, though slow partials let the audio grow past it.
                val to = if (budgeted) minOf(end - PARTIAL_CUT_TO_END, partials.from + window) else end - PARTIAL_CUT_TO_END
                val cut = quietestWindow(buffer.samples, to - (PARTIAL_CUT_FROM_END - PARTIAL_CUT_TO_END), to)
                stripTrailingPunctuation(transcribe(buffer.copyRange(partials.from, cut)))
                    .takeIf { it.isNotEmpty() }?.let { partials.committed += it }
                paced(decodeStart, cut - partials.from)
                partials.from = cut
            } else {
                // A commit shows nothing, so only a shown partial restarts the quiet check.
                loudSincePartialDb = NearSilence.FLOOR_DB
                val shown = stripTrailingPunctuation(transcribe(buffer.copyRange(partials.from, end)))
                paced(decodeStart, end - partials.from)
                stats.partialAudio(end - partials.from, shown.isEmpty())
                val hypothesis = (partials.committed + shown).filter { it.isNotEmpty() }.joinToString(" ")
                val utterance = stripTrailingPunctuation(partials.stabilizer.update(hypothesis))
                if (utterance.isNotEmpty()) {
                    send(SttEvent.Partial((texts.kept + utterance).joinToString(" "), utterance = utterance))
                    if (!partialSinceOnset) {
                        partialSinceOnset = true
                        Log.d(TIMING_TAG, "first partial ${nowMs() - onsetAt} ms after onset (decode ${nowMs() - decodeStart} ms)")
                    }
                }
            }
            lastPartialAt = nowMs()
            lastPartialMs = lastPartialAt - decodeStart
            stats.partial(lastPartialMs)
        }

        for (hop in hops) {
            // Receiving from a backlog never suspends, so without this a
            // lagging session would ignore cancellation until it caught up.
            ensureActive()
            buffer.append(hop.audio)
            preGain.append(hop.preGain)
            if (budgeted) {
                val db = NearSilence.rmsDb(hop.preGain)
                recentHopDb.addLast(db)
                if (recentHopDb.size > PARTIAL_QUIET_REFERENCE_HOPS) recentHopDb.removeFirst()
                loudSincePartialDb = maxOf(loudSincePartialDb, db)
            }

            while (buffer.hasWindow()) {
                val window = buffer.takeWindow()
                val vadStart = System.nanoTime()
                vad.feed(window, earlyVad)
                stats.vadWindow(System.nanoTime() - vadStart)
                if (earlySilence && earlyVad?.isSpeechDetected() == true) earlySilence = false
                if (turn.open) gate?.append(window)

                if (!isSpeechStarted && vad.isSpeechDetected()) {
                    isSpeechStarted = true
                    buffer.onset = buffer.offset
                    if (turn.open) {
                        // Smart Turn: speech again before the verdict. The
                        // turn goes on, and so do its partials.
                        gate?.resume()
                    } else {
                        buffer.speechStart = (buffer.offset - PREROLL_SAMPLES).coerceAtLeast(0)
                        partials.reset(from = buffer.speechStart)
                        if (gate != null) {
                            turn.open = true
                            gate.start(buffer.copyRange(buffer.speechStart, buffer.offset))
                        }
                    }
                    lastPartialAt = nowMs()
                    lastPartialMs = 0
                    if (budgeted) loudSincePartialDb = NearSilence.rmsDb(hop.preGain)
                    onsetAt = lastPartialAt
                    if (partialAtOnset) lastPartialAt -= PARTIAL_INTERVAL_MS + 1
                    partialSinceOnset = false
                    send(SttEvent.SpeechStarted)
                }
            }

            // Before any partial: a Final never waits behind one.
            drainSegments(atStop = false)
            speculate()

            if (gate != null && turn.open) {
                if (gate.poll()) {
                    endTurn()
                } else if (isSpeechStarted && turn.end >= 0 && buffer.offset - buffer.speechStart > maxTurnSamples) {
                    // The turn has grown to Whisper's window: it ends at its
                    // last segment boundary, and the speech in progress (from
                    // its pre-roll) starts the next turn.
                    finishTurn(next = maxOf(turn.end, buffer.onset - PREROLL_SAMPLES))
                    partials.reset()
                    gate.start(buffer.copyRange(0, buffer.offset))
                    // The turn stays open, so the trim between turns below never runs (F13).
                    preGain.dropBefore(buffer.start - PreGainAudio.LOOKBACK_SAMPLES)
                }
            }

            // Still speaking at the cap, with no segment boundary to end at.
            if (isSpeechStarted && UtteranceCap.isDue(buffer.offset - buffer.speechStart, maxDecodeSamples)) cutAtCap()

            for (event in lag.update(captured(), hop.index + 1)) send(event)

            // A partial decode can't be interrupted, and the hops that queue
            // up meanwhile are the VAD's to see first. Waiting as long as the
            // last decode took lets the VAD catch up (a closed segment then
            // goes to drainSegments, not behind another partial) and keeps a
            // slow model's partials from taking all its time.
            // Behind the mic, partials wait until the session has caught up.
            // (A Smart Turn waiting in silence gets none: isSpeechStarted is off.)
            // #201, budgeted: nor does audio that has been quiet since the last shown partial began. It
            // can't change what is shown, and in the silence after the speech such a partial is the one
            // the Final's decode would wait behind.
            val quietSincePartial = budgeted && loudSincePartialDb < (recentHopDb.maxOrNull() ?: NearSilence.FLOOR_DB) - PARTIAL_QUIET_DROP_DB
            if (livePartials && options.partials && isSpeechStarted && !earlySilence && !(catchUp && lag.catchingUp) && !partialsPaused &&
                !quietSincePartial && nowMs() - lastPartialAt > maxOf(PARTIAL_INTERVAL_MS, lastPartialMs)
            ) {
                partial()
            }

            // Between utterances only the pre-roll can still be needed; drop
            // older audio so a long silent session doesn't grow the buffer.
            if (!isSpeechStarted && !turn.open) {
                if (buffer.offset > PREROLL_SAMPLES) buffer.dropFirst(buffer.offset - PREROLL_SAMPLES)
                preGain.dropBefore(buffer.fed - PreGainAudio.LOOKBACK_SAMPLES)
            }
        }

        // The capture ended (stop(), or a lost mic): the utterance in progress becomes a
        // segment (what the VAD has windowed of it) and is handled as the
        // last one: joined to what is kept, or (Smart Turn) ends its turn.
        if (isSpeechStarted) {
            vad.flush()
            drainSegments(atStop = true)
        }
        // A turn waiting for its verdict ends with the session.
        if (turn.open) endTurn()

        lag.logSummary()
        if (budgeted) {
            Log.d(TIMING_TAG, "partial pace ${partialPace!!.msPerSecond} ms per s, window ${samplesMs(partialPace.windowSamples(partialBudgetMs))} ms")
        }
        preGainPeak = preGain.peak
        bufferPeak = buffer.peak
        stats.log()
    }

    /** [audio] cut to its last [maxDecodeSamples] ([UtteranceCap.capped]). */
    private fun capped(audio: FloatArray): FloatArray = UtteranceCap.capped(audio, maxDecodeSamples)

    /**
     * The model's text, trimmed (sherpa returns Whisper's with a leading
     * space). Once the session is cancelled, none: the decode would be
     * nobody's, and could only hold the engine.
     */
    private fun transcribe(samples: FloatArray): String {
        if (cancelled) throw CancellationException("Session cancelled")
        return transcriber.transcribe(samples, MIC_SAMPLE_RATE) { cancelled }.trim()
    }
}

/**
 * One 100 ms mic hop as the consumer gets it: [audio] after the high-pass and
 * any [SoftAgc], for the VAD and the model; [preGain] the same instants before the
 * gain (the same array when nothing else runs), for [NearSilence]. [index]
 * counts hops from 0 since the mic opened, for the [LagMonitor].
 */
internal class MicHop(val audio: FloatArray, val preGain: FloatArray, val index: Int)

/**
 * What every capture does to each raw mic hop: [micSession]'s producer for a
 * live session, and the A/B benchmark's take recorder, so a take sounds to
 * the engines as a live session would (#150). The [AudioPreprocessor]
 * high-pass filters the hop in place, then [SoftAgc] runs on a copy when the
 * capture has no platform AGC, then the [isolator] when the session runs voice
 * isolation (#188, [SessionOptions.voiceIsolation], only beside a denoiser),
 * then the [denoiser] when the session runs noise reduction (#169,
 * [SessionOptions.noiseReduction]; without either the hop is today's, bit for
 * bit). [MicHop.preGain] is the filtered hop, before all of them, delayed as
 * the isolator and the denoiser delay the audio ([audioDelay]), so the
 * near-silence checks read the instants the VAD and the model hear: they
 * need levels from before SoftAgc, which lifts quiet audio by up to 20 dB,
 * so they can't read the processed audio itself. A
 * denoiser that throws is dropped and the capture goes on without it; the
 * isolator then stops too (it passes audio through, still delayed), as it does
 * itself when it fails or can't keep up ([VoiceIsolator]). One per capture:
 * all of them keep state across hops. Not thread-safe.
 */
internal class HopPreprocessor(
    hasPlatformAgc: Boolean,
    private var denoiser: Df3Denoiser? = null,
    private val isolator: VoiceIsolator? = null,
) {
    private val highPass = AudioPreprocessor()
    private val gain = if (hasPlatformAgc) null else SoftAgc()
    private var count = 0

    /** [SoftAgc] runs: the capture has no platform AGC. */
    val softAgc: Boolean get() = gain != null

    /** Something after the high-pass changes the audio (SoftAgc, the isolator or the denoiser), so [MicHop.preGain] isn't [MicHop.audio]. */
    val changesAudio: Boolean = gain != null || denoiser != null || isolator != null

    /** DeepFilterNet3 runs ([denoiser]). */
    val denoises: Boolean get() = denoiser != null

    /** Voice isolation runs: there is an [isolator] and it hasn't stopped. */
    val isolates: Boolean get() = isolator != null && isolator.stopped == null

    private var isolationStopLogged = false
    private var preGainHeld = FloatArray(0) // filtered samples the audio hasn't reached yet

    /**
     * How far [MicHop.audio] trails the filtered input, in samples: the isolator's fixed delay (it keeps it
     * after a stop) and the denoiser's (gone with it when it fails, as its audio is). 0 without either.
     */
    val audioDelay: Int
        get() = (if (isolator != null) VoiceIsolator.LATENCY else 0) +
            (denoiser?.let { it.padding + Df3Denoiser.MODEL_DELAY } ?: 0)

    /** [raw] (filtered in place) as the next [MicHop], numbered from 0. */
    fun process(raw: FloatArray): MicHop {
        val filtered = highPass.process(raw)
        val gained = gain?.process(filtered.copyOf()) ?: filtered
        val audio = denoise(isolate(gained))
        return MicHop(audio, preGain = delayed(filtered, audioDelay), index = count++)
    }

    /**
     * [hop] [delay] samples late, as the audio is (zeros before the first sample); when the delay shrinks
     * (the denoiser failed) the samples the audio skipped are skipped here too. Without a delay, [hop] itself.
     */
    private fun delayed(hop: FloatArray, delay: Int): FloatArray {
        if (delay == 0 && preGainHeld.isEmpty()) return hop
        val all = preGainHeld + hop
        val need = delay + hop.size
        val line = if (all.size < need) FloatArray(need - all.size) + all else all.copyOfRange(all.size - need, all.size)
        preGainHeld = line.copyOfRange(hop.size, line.size)
        return line.copyOf(hop.size)
    }

    /**
     * The capture has ended: closes the isolator, if any (a warm-up still running stops), and logs how it went
     * (numbers only). The owner check's verdict goes to a debug line: whether someone else used the phone mustn't
     * reach a release build's log, where a bug report would carry it.
     */
    fun finishIsolation() {
        val iso = isolator ?: return
        iso.close()
        Log.i(
            SESSION_TAG,
            String.format(
                Locale.ROOT,
                "Voice isolation: locked=%s switchMs=%s load=%.3f stopped=%s hops=%d",
                iso.lockedAtSeconds?.let { String.format(Locale.ROOT, "%.2fs", it) } ?: "no",
                iso.switchMillis?.toString() ?: "-", iso.load, iso.stopped ?: "no", count,
            ),
        )
        iso.ownerCheck?.let { Log.d(SESSION_TAG, "Voice isolation owner check: owner=$it") }
    }

    /** [hop] through the [isolator], logging once when it stops. */
    private fun isolate(hop: FloatArray): FloatArray {
        val iso = isolator ?: return hop
        val wasLocked = iso.locked
        val out = iso.process(hop)
        if (!wasLocked && iso.locked) Log.i(SESSION_TAG, "Voice isolation locked on at hop $count")
        val why = iso.stopped
        if (why != null && !isolationStopLogged) {
            isolationStopLogged = true
            Log.i(SESSION_TAG, "Voice isolation stopped ($why) at hop $count; the audio passes through")
        }
        return out
    }

    /** [hop] through the [denoiser]; one that fails is dropped for the rest of the capture, which goes on without it. */
    private fun denoise(hop: FloatArray): FloatArray {
        val d = denoiser ?: return hop
        return try {
            d.process(hop)
        } catch (e: Exception) {
            Log.w(SESSION_TAG, "Noise reduction failed; the rest of this session goes without it", e)
            denoiser = null
            isolator?.stop("noise reduction stopped") // x7 alone isn't the tested pair (#186)
            hop
        }
    }
}

/**
 * The part every [ListeningSession] shares: open the mic, run a producer that
 * high-pass filters each 100 ms hop (then applies [SoftAgc] to a copy if the
 * capture has no platform AGC, voice isolation with [voiceIsolation] and
 * DeepFilterNet3 with [noiseReduction]: [HopPreprocessor]), sends [SttEvent.Level] and queues the hop,
 * and hand the queue to [consume] on [Dispatchers.Default], with how many hops
 * the mic has captured so far (for the [LagMonitor]). A capture with a
 * backlog ([MicCapture.backlogHops], the engine's [EarlyMic]) gets no Level
 * for it, and counts it as captured from the start. Maps failures to
 * [SttEvent.Error] ([SttErrorKind.MIC] for the mic, [SttErrorKind.RECOGNITION]
 * for anything [consume] throws) as the last event, and always closes the mic.
 * What was heard comes before that Error (#284): a mic that fails ends the
 * queue as a stop would, so [consume] flushes the utterance in progress, and
 * the texts kept until then ([ended]) are sent whatever failed.
 *
 * The queue is unbounded for a live mic, which won't wait. A non-live capture
 * ([MicCapture.live], a caller's stream, #90) gets [NON_LIVE_QUEUED_HOPS]
 * instead: the producer then reads it only as fast as [consume] takes hops,
 * so the captured count stays within a few hops of what was consumed. Its
 * backlog isn't added up front either: its hops are counted as they pass.
 * A file then never registers as lag. A [paced][MicCapture.paced] stream
 * (a caller's pipe, written as it records, #118) adds what waits read but
 * untaken in the engine's [EarlyMic] ([MicCapture.pendingHops]), so the
 * [LagMonitor] sees the session fall behind the caller and partials are
 * skipped as for the mic. A stream never marks the engine too slow:
 * `SherpaSttEngine` drops its [SttEvent.TooSlow].
 *
 * The session's [LagMonitor] is made here and handed to [consume], which
 * reports its progress to it. A live capture stops at the cap (#154): once
 * the session is [LagMonitor.MAX_BEHIND_SECONDS] behind the mic, beyond the
 * model load's backlog ([LagMonitor.backlogFull]), the producer closes the
 * capture, sends [SttEvent.TooFarBehind] and ends the queue, as a stop would: [consume] still
 * gets every hop captured until then. The producer checks it per hop, so it
 * holds while [consume] is stuck in a long decode. A non-live capture is
 * never stopped: the caller paces it (#118).
 *
 * @param isStopRequested polled per hop; true ends capture and closes the queue,
 *   so [consume] can flush and return.
 * @param onStart runs before the mic opens (reset the VAD).
 * @param noiseReduction the session runs DeepFilterNet3 ([SessionOptions.noiseReduction]):
 *   [newDenoiser]'s denoiser is made before the mic opens, which then opens
 *   without the platform noise suppressor, and each hop goes through it. A
 *   model that won't load gives no denoiser and keeps the suppressor. Only a
 *   [live][MicCapture.live] capture gets it: a caller's stream (#90) may be
 *   a file or audio the caller has already cleaned.
 * @param newDenoiser the denoiser for this capture ([NoiseReduction]; tests give their own).
 * @param voiceIsolation the session runs voice isolation ([SessionOptions.voiceIsolation]),
 *   only beside a denoiser that has loaded (the pair #186 benched): [newIsolator]'s
 *   isolator is made before the mic opens. A live capture only, as DF3.
 * @param newIsolator the isolator for this capture ([VoiceIsolation]; tests give their own).
 * @param ended the session's last events once [consume] is done ([FinishedUtterances.ended]); before an
 *   Error, without [SttEvent.NoSpeech].
 */
internal fun micSession(
    openMic: (hopSamples: Int, platformNs: Boolean) -> MicCapture,
    isStopRequested: () -> Boolean,
    onStart: () -> Unit = {},
    noiseReduction: Boolean = false,
    newDenoiser: () -> Df3Denoiser? = NoiseReduction::denoiserOrNull,
    voiceIsolation: Boolean = false,
    newIsolator: () -> VoiceIsolator? = { VoiceIsolation.isolatorOrNull() },
    ended: () -> List<SttEvent> = { emptyList() },
    consume: suspend ProducerScope<SttEvent>.(hops: ReceiveChannel<MicHop>, captured: () -> Int, lag: LagMonitor) -> Unit,
): Flow<SttEvent> = channelFlow {
    onStart()

    // Loaded before the mic opens (the engine asked NoiseReduction.ready(), so it's in memory): a model
    // that won't load leaves the platform noise suppressor on.
    val loadedDenoiser = if (noiseReduction) newDenoiser() else null
    // Only beside DF3 (#186's pair); loaded before the mic opens too (the engine asked VoiceIsolation.ready()).
    val loadedIsolator = if (voiceIsolation && loadedDenoiser != null) newIsolator() else null
    val capture = try {
        openMic(StreamingSession.MIC_HOP_SAMPLES, loadedDenoiser == null)
    } catch (e: MicCaptureException) {
        Log.w(SESSION_TAG, "Couldn't open the microphone", e)
        send(SttEvent.Error(SttErrorKind.MIC, e.message ?: "Couldn't open the microphone"))
        return@channelFlow
    }

    var producer: Job? = null
    val lostMic = AtomicReference<MicCaptureException?>()
    val failure: SttEvent.Error? = try {
        send(SttEvent.Ready)
        val hops = Channel<MicHop>(if (capture.live) Channel.UNLIMITED else NON_LIVE_QUEUED_HOPS)
        val captured = AtomicInteger()
        // A live backlog was captured before the session started, so it counts from the start.
        val capturedSoFar = { if (capture.live) maxOf(captured.get(), capture.backlogHops) else captured.get() + capture.pendingHops }
        val lag = LagMonitor()
        producer = launch(Dispatchers.IO) {
            val preprocessor = HopPreprocessor(
                capture.hasPlatformAgc,
                loadedDenoiser?.takeIf { capture.live },
                loadedIsolator?.takeIf { capture.live },
            )
            if (preprocessor.softAgc) Log.i(SESSION_TAG, "No platform AGC: software gain control on")
            if (noiseReduction && capture.live) {
                Log.i(SESSION_TAG, if (preprocessor.denoises) "Noise reduction on" else "Noise reduction wanted, but its model didn't load")
            }
            if (voiceIsolation && capture.live) {
                Log.i(SESSION_TAG, if (preprocessor.isolates) "Voice isolation on" else "Voice isolation wanted, but it or noise reduction didn't load")
            }
            var full = false // the backlog reached the cap: no more hops
            try {
                capture.hops.takeWhile { !isStopRequested() && !full }.collect { raw ->
                    val hop = preprocessor.process(raw)
                    // The backlog's levels went to the meter while the model loaded.
                    if (hop.index >= capture.backlogHops) trySend(SttEvent.Level(NearSilence.rmsDb(hop.audio)))
                    captured.incrementAndGet()
                    hops.send(hop)
                    val behind = capturedSoFar() - lag.processed
                    if (capture.live && LagMonitor.backlogFull(behind, capture.backlogHops)) {
                        full = true
                        Log.i(SESSION_TAG, String.format(Locale.ROOT, "%.1f s behind the mic: stopping it", LagMonitor.seconds(behind)))
                        // Ends the hops at once (EarlyMic: at most the hop being captured is lost),
                        // before a send that may wait for the collector.
                        capture.close()
                        send(SttEvent.TooFarBehind)
                    }
                }
                hops.close()
            } catch (e: CancellationException) {
                hops.close()
                throw e
            } catch (e: Exception) {
                // For the consumer the capture ends as at a stop, with every hop heard until now; the
                // Error follows what it makes of them. The mic (its media focus, a headset) is given back now.
                Log.e(SESSION_TAG, "Microphone failed mid-session", e)
                lostMic.set(e as? MicCaptureException ?: MicCaptureException("Microphone failed", e))
                capture.close()
                hops.close()
            } finally {
                preprocessor.finishIsolation()
            }
        }
        consume(hops, capturedSoFar, lag)
        val lost = lostMic.get()
        sendAll(if (lost == null) ended() else ended() - SttEvent.NoSpeech)
        lost?.let { SttEvent.Error(SttErrorKind.MIC, it.message ?: "Microphone failed") }
    } catch (e: CancellationException) {
        throw e // the collector went away: no Error, just clean up
    } catch (e: Exception) {
        Log.e(SESSION_TAG, "Recognition failed", e)
        sendAll(ended() - SttEvent.NoSpeech)
        SttEvent.Error(SttErrorKind.RECOGNITION, e.message ?: "Recognition failed")
    } finally {
        producer?.cancel()
        capture.close() // also unblocks a mic read in progress
    }

    if (failure != null) {
        producer?.join() // no Level may follow the Error
        send(failure)
    }
}.flowOn(Dispatchers.Default)

private const val SESSION_TAG = "StreamingSession"

/**
 * [micSession]'s queue for a non-live capture: enough to overlap a read with
 * a decode, and far below [LagMonitor.BEHIND_SECONDS] (15 hops), so the lag
 * it allows (this plus the hop in hand) never reads as falling behind.
 */
internal const val NON_LIVE_QUEUED_HOPS = 4

/**
 * Log how quiet an utterance was, from its pre-gain level [rmsDb], and
 * return it. Numbers only, never audio: this is what calibrates
 * [NearSilence.THRESHOLD_DB].
 */
internal fun judgeQuiet(rmsDb: Float, samples: Int): Quiet {
    val quiet = NearSilence.quiet(rmsDb)
    Log.d(
        NearSilence.LOG_TAG,
        String.format(
            Locale.ROOT,
            "utterance rms=%.1f dBFS samples=%d nearSilent=%b silent=%b",
            rmsDb, samples, quiet.nearSilent, quiet.silent,
        ),
    )
    return quiet
}

/**
 * The session's audio before [SoftAgc], addressed like [VadSegment.start]:
 * by sample index since the VAD's reset. Near-silence is judged on this
 * (#20): the gain lifts quiet noise by up to 30 dB, after which almost
 * nothing reads as near-silent. Holds the utterance in progress plus
 * [LOOKBACK_SAMPLES] before it; not thread-safe.
 */
internal class PreGainAudio {
    private val audio = SampleBuffer()

    /** The index of the first sample held. */
    var heldFrom = 0
        private set

    /** Samples held. */
    val size: Int get() = audio.size

    /** The most samples held at once. */
    var peak = 0
        private set

    fun append(samples: FloatArray) {
        audio.append(samples)
        peak = maxOf(peak, audio.size)
    }

    /** RMS in dBFS of [count] samples from index [start], clipped to what is held. */
    fun rmsDb(start: Int, count: Int): Float {
        val from = (start - heldFrom).coerceIn(0, audio.size)
        val to = (start + count - heldFrom).coerceIn(from, audio.size)
        return NearSilence.rmsDb(audio.copyRange(from, to))
    }

    /** [NearSilence.loudestWindowDb] of [count] samples from index [start], clipped to what is held. */
    fun loudestWindowDb(start: Int, count: Int): Float {
        val from = (start - heldFrom).coerceIn(0, audio.size)
        val to = (start + count - heldFrom).coerceIn(from, audio.size)
        return NearSilence.loudestWindowDb(audio.copyRange(from, to))
    }

    /** Forget the audio before index [index]. */
    fun dropBefore(index: Int) {
        val n = (index - heldFrom).coerceIn(0, audio.size)
        audio.dropFirst(n)
        heldFrom += n
    }

    companion object {
        /**
         * Audio kept before the utterance (2 s): Silero's segment starts a
         * little before it reports speech (by its min speech duration, 0.25
         * s, and a few windows), so this is ample.
         */
        const val LOOKBACK_SAMPLES = 2 * MIC_SAMPLE_RATE
    }
}

/**
 * Where to cut a long utterance's partial audio: the start of the quietest
 * VAD window (by energy, in half-window steps) that fits in [buffer] from
 * [from] to [to]. Returns [to] if no window fits.
 */
internal fun quietestWindow(buffer: SampleBuffer, from: Int, to: Int): Int {
    val window = StreamingSession.VAD_WINDOW_SIZE
    var best = Double.MAX_VALUE
    var at = to
    var i = from.coerceAtLeast(0)
    while (i + window <= to) {
        val w = buffer.copyRange(i, i + window)
        var energy = 0.0
        for (x in w) energy += x.toDouble() * x
        if (energy < best) {
            best = energy
            at = i
        }
        i += window / 2
    }
    return at
}

/**
 * An utterance's audio: [buffer] from [start] up to where the VAD's segment
 * begins ([segmentStart], an index into [buffer]), then the [segment]. If the
 * segment begins at or before [start] (or before the buffer, just after the
 * previous utterance), it is used as is: the pre-roll never reaches back into
 * audio the previous utterance already had.
 */
internal fun withPreroll(buffer: SampleBuffer, start: Int, segmentStart: Int, segment: FloatArray): FloatArray =
    if (segmentStart <= start) segment else buffer.copyRange(start, segmentStart) + segment

/** A growable float buffer: unboxed audio, amortised appends. Not thread-safe. */
internal class SampleBuffer {
    private var data = FloatArray(MIC_SAMPLE_RATE * 2)

    var size = 0
        private set

    fun append(samples: FloatArray) {
        val needed = size + samples.size
        if (needed > data.size) data = data.copyOf(maxOf(needed, data.size * 2))
        samples.copyInto(data, destinationOffset = size)
        size = needed
    }

    fun copyRange(from: Int, to: Int): FloatArray {
        require(from in 0..to && to <= size) { "range $from..$to outside 0..$size" }
        return data.copyOfRange(from, to)
    }

    /** Remove the first [count] samples. */
    fun dropFirst(count: Int) {
        require(count in 0..size) { "can't drop $count of $size samples" }
        data.copyInto(data, destinationOffset = 0, startIndex = count, endIndex = size)
        size -= count
    }
}

/**
 * [StreamingSession]'s audio of the utterance in progress (Smart Turn: of the
 * turn) and its positions in it. A position is counted two ways: as an index
 * into [samples], and as a stream position, counted like [VadSegment.start]
 * (samples fed to the VAD since its reset); [toStream] and [toIndex] convert.
 * Drop audio only through [dropFirst], which shifts every index here. The
 * session's other indices into it ([TurnState.end], [PartialState.from]) are
 * reset where it drops audio, or before their next use. Not thread-safe.
 */
internal class UtteranceBuffer {
    /** The audio, for reading; drop it only with [dropFirst]. */
    val samples = SampleBuffer()

    /** Samples of [samples] already fed to the VAD. */
    var offset = 0
        private set

    /** Samples fed to the VAD since its reset: the stream position of [samples]`[offset]`. */
    var fed = 0
        private set

    /**
     * Where the utterance starts: its onset minus the pre-roll. In Smart Turn
     * mode, where the turn starts: its audio stays across its segments until
     * the turn ends.
     */
    var speechStart = 0

    /** The latest onset. */
    var onset = 0

    /** The stream position of [samples]`[0]`. */
    val start: Int get() = fed - offset

    fun toStream(index: Int): Int = start + index

    fun toIndex(position: Int): Int = position - start

    /** The most samples held at once. */
    var peak = 0
        private set

    fun append(audio: FloatArray) {
        samples.append(audio)
        peak = maxOf(peak, samples.size)
    }

    fun copyRange(from: Int, to: Int): FloatArray = samples.copyRange(from, to)

    /** A whole VAD window is waiting (and more audio after it). */
    fun hasWindow(): Boolean = offset + StreamingSession.VAD_WINDOW_SIZE < samples.size

    /** The next VAD window, counted as fed. */
    fun takeWindow(): FloatArray {
        val window = samples.copyRange(offset, offset + StreamingSession.VAD_WINDOW_SIZE)
        offset += window.size
        fed += window.size
        return window
    }

    /**
     * Forget the first [count] samples. The utterance in progress (or the
     * next one) then starts at the buffer's start; the other indices shift.
     */
    fun dropFirst(count: Int) {
        samples.dropFirst(count)
        offset -= count
        onset -= count
        speechStart = 0
    }
}

/**
 * [StreamingSession]'s live partials of the utterance in progress: they
 * decode the buffer from [from] to what the VAD has seen; the text of the
 * audio before [from] (long utterances only) is [committed].
 */
private class PartialState {
    var from = 0
    val committed = mutableListOf<String>()
    val stabilizer = PartialStabilizer()

    /** A new utterance, or the rest of a cut one, starting at [from]. */
    fun reset(from: Int = 0) {
        this.from = from
        committed.clear()
        stabilizer.reset()
    }
}

/** [StreamingSession]'s Smart Turn in progress. */
private class TurnState {
    /** A turn is in progress: speaking, or waiting for the verdict. */
    var open = false

    /** Where the turn's last closed segment ends in the buffer; -1 before its first. */
    var end = -1

    /** As quiet as the turn's loudest segment. */
    var quiet = Quiet.SILENT

    /** The loudest window of the turn's segments (their part after a cut), before [SoftAgc] (#77). */
    var levelDb = NearSilence.FLOOR_DB

    /** The turn's audio starts at a forced cut. */
    var fromCut = false

    /**
     * The turn started at a forced cut, and the only segment closed since is
     * the cut's rest (or none yet): it is judged as a rest, decoded only if
     * it holds speech. A further segment means the speaker went on, however
     * quietly.
     */
    var restOnly = false

    /** Forget the turn's segments (the caller drops their audio). */
    fun reset() {
        end = -1
        quiet = Quiet.SILENT
        levelDb = NearSilence.FLOOR_DB
        fromCut = false
        restOnly = false
    }
}

private fun samplesMs(samples: Int): Long = samples * 1000L / MIC_SAMPLE_RATE

/**
 * Where one session's time went (#91), logged once at its end under
 * [StreamingSession.TIMING_TAG] at debug level: numbers only. The VAD's cost
 * (Silero's [SpeechVad.acceptWaveform] per 32 ms window) and each partial's
 * decode. Finals log their own line ([StreamingSession]'s `decodeFinal`),
 * and [sendAll] stamps each one `final sent` ([finalSent]).
 */
internal class SessionStats {
    private var vadNanos = 0L
    private var vadWindows = 0
    private var vadMaxNanos = 0L
    private val partialMs = mutableListOf<Long>()
    private val partialAudio = mutableListOf<String>() // ms of audio, "e" when the text was empty

    fun vadWindow(nanos: Long) {
        vadNanos += nanos
        vadWindows++
        if (nanos > vadMaxNanos) vadMaxNanos = nanos
    }

    fun partial(ms: Long) {
        partialMs += ms
    }

    fun partialAudio(samples: Int, empty: Boolean) {
        partialAudio += samplesMs(samples).toString() + if (empty) "e" else ""
    }

    fun log() {
        val sorted = partialMs.sorted()
        Log.d(
            StreamingSession.TIMING_TAG,
            "session vad=${vadNanos / 1_000_000}ms/${vadWindows}win max=${vadMaxNanos / 1000}us " +
                "partials=${partialMs.size} total=${partialMs.sum()}ms median=${sorted.getOrNull(sorted.size / 2) ?: 0}ms " +
                "max=${sorted.lastOrNull() ?: 0}ms each=${partialMs.joinToString(",")} audio=${partialAudio.joinToString(",")}",
        )
    }

    companion object {
        /**
         * A Final is being sent, in [android.os.SystemClock.elapsedRealtime]:
         * the surfaces' `delivered` stamps pair with it.
         */
        fun finalSent() {
            Log.d(StreamingSession.TIMING_TAG, "final sent t=${android.os.SystemClock.elapsedRealtime()}")
        }
    }
}

/**
 * Send [events] in order, stamping each Final ([SessionStats.finalSent]) for
 * the timing kit. Both sessions send their [FinishedUtterances] events this way.
 */
internal suspend fun ProducerScope<SttEvent>.sendAll(events: List<SttEvent>) {
    for (event in events) {
        if (event is SttEvent.Final) SessionStats.finalSent()
        send(event)
    }
}

/** #91: a Final decoded ahead ([from], [to]) counted like [VadSegment.start]; [decodedAt] is the mic's position when it finished. */
private class Speculation(val from: Int, val to: Int, val text: String, val decodeMs: Long, val decodedAt: Int)
