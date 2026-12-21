# Small Turkish engines for small phones: mihu v2 and kulak against Whisper turbo (#245, 2026-12-20)

**Question.** Ruling 16 drops the Turkish Zipformer, which leaves Turkish on small or slow phones with only Whisper
turbo (1 GB, slow there). data-curator #231 found two small sherpa-onnx candidates: mihu's
`turkish-stt-66m-v2` (a streaming Zipformer2, licence Max's call) and ufak AI's `ufakzeka-kulak` (a FastConformer
TDT, Apache-2.0). How accurate are they on our harness, how fast and how big on a Pixel 6a, and should one of them
be the Turkish engine where turbo doesn't fit, or even replace turbo?

**Decision (#259, 2026-12-20).** kulak, on every phone: the app recommends it for Turkish at every speed and amount
of memory, turbo included where it fits ("no speed exception for turbo"), and still offers turbo for Turkish.

## Answer in short

- **On a Pixel 6a, Whisper turbo is not usable for Turkish; both candidates are.** In the bench service (which runs
  without the phone's fastest cores; ratios hold) turbo decodes Turkish at 1.2–2.0× real time (slower than speech) and its text comes 10–36 s after the speaker stops, with 2.1 GB of its own
  memory. kulak decodes in 0.02× turbo's time (RTF 0.02–0.05, half the Zipformer's), mihu in 0.10× (RTF 0.12–0.19,
  2.7× the Zipformer's); for both the text lands 0.6–1.7 s after the speaker stops, the same as the Zipformer's, so
  their decode adds little to the wait. Own memory: kulak 388 MB at a 27 s utterance, mihu 162 MB.
- **Accuracy: both are behind turbo, mihu by less.** Over FLEURS's 400 clips, digits on, apostrophes joined
  (#181's headline scoring): turbo 7.4, mihu v2 8.1, kulak 8.9, the dropped Zipformer 8.8. **Turbo's 7.4 includes one
  clip where it loops** (a 5.5 s, 8-word sentence written 11 times, 82 errors). The bench's build was older than #177's
  loop-guard fix; today's app stops that loop after one copy (#256). That one
  clip makes both candidates look level with turbo (mihu +0.7, −2.0 … +2.5; kulak +1.6, −1.1 … +3.4). On the other
  399 clips turbo makes 6.2 and both are clearly behind: mihu +1.9 (+1.0 … +2.8), kulak +2.8 (+1.9 … +3.6). mihu beats
  kulak: kulak +0.8 (+0.1 … +1.7) over mihu.
- **Max's "≤ ~9 % on FLEURS-tr" bar** was set beside #181's figures, which split words at apostrophes (turbo 8.3,
  Zipformer 12.1). Scored that way: turbo 8.3 (7.2 without its loop), **mihu 8.5, kulak 10.3**, Zipformer 11.9. mihu
  meets the bar under both scorings; kulak meets it only with joined apostrophes (8.9): its apostrophes differ from
  FLEURS's more often (e.g. "Volkan'ına" for "volkanına"; splitting adds 1.4 points to kulak, 0.4 to mihu, 0.9 to turbo). kulak still beats the Zipformer clearly there: −1.6 (−2.3 … −0.9).
- **Where they lose most is numbers.** On the 79 clips with a digit in the reference: turbo 8.2, mihu 12.9, kulak
  14.7 (both differences outside the noise). Both write numbers as words, and the app's `TurkishItn` turns most into
  digits (62 and 79 clips changed), but not FLEURS's units and small numbers ("70 km", "4 kayakçı"), as in #181. On the
  320 clips without digits or the loop: turbo 5.7, mihu 6.8 (+1.2, +0.3 … +2.2), kulak 7.4 (+1.8, +1.0 … +2.6).
- **Written form.** Both write capitals and punctuation, which the WER above doesn't score. With case kept and
  `. , ? ! : ;` counted as words (399 clips): turbo 12.6, kulak 14.7 (+2.1), mihu 15.0 with its card's 4-path beam
  search (+2.5) and **18.9 with the app's greedy search** (+6.4): greedy drops mihu's closing full stop on three clips
  in four (26 % of its texts end in `.?!`, 96 % with the beam; more tail padding doesn't bring it back). kulak ends
  100 % of its texts with a mark and writes the most commas (0.63 per reference comma; turbo 0.47).
- **kulak's input gain of 8 doesn't matter at the app's levels.** Its card asks for it in sherpa-onnx; on audio
  already brought to −25 dBFS (the harness's stand-in for the phone's gain control) gains 1, 4, 8 and 16 are all
  within 0.3 points, and on SoftAgc input it is the same. The app can run it without a gain.

**Recommendation: mihu v2 is the better small Turkish engine if Max accepts its licence; otherwise kulak, which
still clearly beats the Zipformer. Neither should replace turbo where turbo runs well.**

- **mihu v2** is the only small engine here that meets the ≤ ~9 % bar however apostrophes are scored, is
  significantly more accurate than kulak, streams with partials (first partial 0.2 s), and needs the least memory
  (162 MB). Its costs: the mihu Community License (Max's call; data-curator's record) has **no redistribution grant**,
  so the app would download it from mihu's HF repo at a pinned revision, against D5; it asks for "Powered by mihu"
  on the product and caps revenue; and in the app's greedy search it drops most closing full stops, so it needs
  beam search for this engine (on the host as fast as greedy; not measured on the phone) or a closing mark from
  the cleanup.
- **kulak** (Apache-2.0, re-hostable under D5, 43 MB) is the clean-licence choice: the fastest Turkish engine on the
  6a, the most full stops and commas, as accurate as the Zipformer on words with joined apostrophes and better when
  they are split, plus capitals and punctuation the Zipformer never writes. It misses the bar under split apostrophes
  (10.3) and is weakest on numbers (digit clips +6.4 over turbo).
- **Not a replacement for turbo everywhere.** On the 399 clips without its loop, turbo is 1.9–2.8 points better on
  words, much better on numbers and better on written form. On a phone fast enough for it, turbo stays the better
  Turkish engine; the recommender's speed and memory gates should send slower or smaller phones to the small
  engine. Whether its accuracy is worth turbo's waits on phones that *can* run it slowly (the 6a waits 10–36 s for
  its text) is a product call for Max.
- **A turbo loop the bench's build missed** (FLEURS `9877595235399869111`, both with the harness's AGC and with SoftAgc):
  "Kayak rotasını yürüyüş rotasının bir benzeri olarak düşünün." repeated to the 224-token limit. The bench venv was
  still built from the patches before #177, whose loop guard looked only for blocks of up to 16 tokens (this sentence
  is 20). With #177's guard, as in the app, turbo writes the sentence once on this clip (#256).

## Host accuracy

All runs: the app's pipeline in `tools/asr-bench` (VAD, pre-roll, utterance cap, tail padding as `SherpaBackends`),
2 threads, FLEURS tr_tr test `fleurs-tr-400` (the #175/#181 set), the app's cleanup (`commands/Clean.kt`, Turkish,
"Write numbers as digits" on) on each run's Finals, `score.normalise_world` (lower case, punctuation removed:
**casing and punctuation are not scored** in these tables; see "Written form"), paired 95 % bootstrap against turbo
on the same clips. mihu runs greedy (what the app's `SherpaBackends` does) unless marked beam 4 (its card's
`modified_beam_search`, 4 paths); kulak at its card's gain 8 unless marked.

| Engine | Raw text, WER | Cleanup + digits, WER / CER | ΔWER vs turbo (95 %) | Joined apostrophes, WER | ΔWER (95 %) | Joined, 399 clips without turbo's loop: WER | ΔWER (95 %) | 79 digit clips | 321 without |
|---|---|---|---|---|---|---|---|---|---|
| Whisper turbo | 8.3 | 8.3 / 2.9 | | **7.4** | | **6.2** | | **8.2** | 7.1 |
| mihu v2, greedy | 10.1 | 8.5 / 2.4 | +0.2 (−2.5 … +1.9) | 8.1 | +0.7 (−2.0 … +2.5) | 8.1 | **+1.9** (+1.0 … +2.8) | 12.9 | 6.8 |
| mihu v2, beam 4 | 9.6 | 8.4 / 2.3 | +0.1 (−2.6 … +1.8) | 8.0 | +0.6 (−2.1 … +2.4) | 8.0 | **+1.8** (+0.9 … +2.7) | 12.4 | 6.8 |
| kulak (gain 8) | 12.9 | 10.3 / 2.6 | +2.0 (−0.7 … +3.8) | 8.9 | +1.6 (−1.1 … +3.4) | 8.9 | **+2.8** (+1.9 … +3.6) | 14.7 | 7.4 |
| kulak, gain 1 | 12.8 | 10.1 / 2.6 | +1.8 (−0.9 … +3.6) | 8.8 | +1.5 (−1.3 … +3.2) | | | 14.8 | 7.3 |
| Zipformer 640 ms (dropped) | 14.5 | 11.9 / 2.7 | **+3.6** (+0.8 … +5.5) | 8.8 | +1.5 (−1.3 … +3.2) | 8.9 | **+2.7** (+1.8 … +3.6) | 14.8 | 7.3 |

- **Turbo's loop.** One clip (`9877595235399869111`, no digits) is turbo writing its 8-word sentence 11 times to its
  224-token limit; the bench's guard didn't fire (`loops_stopped` 0) because its build predated #177's guard fix (#256).
  Today's app and harness stop the loop after the first copy, which matches the reference once punctuation is
  dropped. The two small engines write it
  right. With it turbo's 400-clip WER is 1.2 points higher and every interval against turbo widens (whether a resample
  draws that clip decides much of it): the "level with turbo" the 400-clip columns seem to show is that one clip. The 399-clip column (scored with a plain-Python copy of the same normalisation and bootstrap,
  which reproduces the 400-clip figures to 0.1) is the fair comparison of the models; the 400-clip one is what the app gave
  before #177. Today's app is closer to the 399-clip column. Split apostrophes on 399 clips: turbo 7.2, mihu +1.4 (+0.5 … +2.3), mihu
  beam +1.2 (+0.4 … +2.1), kulak +3.1 (+2.3 … +4.0), Zipformer +4.7 (+3.7 … +5.8).
- Characters: both have lower CER than turbo (2.4 and 2.6 against 2.9), inside the noise (−0.5, −3.0 … +0.9 and
  −0.3, −2.8 … +1.1).
- "Raw text" is the model's own output, apostrophes split (FLEURS writes "Afrika'daki"; a model writing
  "afrikadaki" loses two words). The cleanup's digits are the difference to the next column: turbo writes digits
  itself (its texts don't change), mihu and kulak write numbers as words.
- The digit-clip gap (both significant: mihu +4.6 [+2.6 … +7.1], kulak +6.4 [+4.3 … +8.8]) is mostly FLEURS style
  the rules leave as spoken ("70 kilometre" for "70 km", small numbers as words) plus names: "Doktor malar mala su
  romanyon 29 sinsin Nati'nin" (mihu) and "Sinsimnati'nin" (kulak) for "Dr. Malar Malasubramanian, 29,
  Cincinnati'nin" (turbo: "Dr. Malar Malasub Ramayan 29 Cincinnati'nin").
- kulak's gains: 1 → 8.8, 4 → 8.9, 8 → 8.9, 16 → 9.1 (joined, digits on), all inside each other's noise.
- On SoftAgc input (`--no-agc --soft-agc`: a phone without a platform gain control, the 6a's case) every engine
  is within 0.3 points of its AGC run: turbo 7.4, mihu 8.4, kulak 8.8.
- The Zipformer's figures are all about 0.2 below #181's (8.8 against 9.0; 14.8 and 7.3 against 15.0 and 7.5) with
  the same files and scoring; the harness and the cleanup have changed since (not traced).

Sample (a clip with digits; digits on):

```
ref:   Yerkabuğu yakın tarafta yaklaşık 70 km, uzak tarafta ise 100 km kalınlığındadır.
turbo: Yer kabuğu yakın tarafta yaklaşık 70 km, uzak tarafta ise 100 km kalınlığındadır.
mihu:  Yer kabuğu yakın tarafta yaklaşık 70 kilometre uzak tarafta ise 100 kilometre kalınlığındadır.
kulak: Yer kabuğu yakın tarafta yaklaşık 70 kilometre, uzak tarafta ise 100 kilometre kalınlığındadır.
```

## Written form

`asrbench.report_245` on the same texts (digits on): cased WER keeps case and drops punctuation; written WER also
counts `. , ? ! : ;` as words. FLEURS references end every sentence with a mark.

| Engine | Cased WER | ΔCased (95 %) | Written WER | ΔWritten (95 %) | Ends in . ? ! | Commas per ref comma |
|---|---|---|---|---|---|---|
| Whisper turbo | **10.5** | | **13.7** | | 99 % | 0.47 |
| mihu v2, greedy | 12.0 | +1.5 (−1.3 … +3.4) | 18.9 | **+5.2** (+2.4 … +7.1) | 26 % | 0.24 |
| mihu v2, beam 4 | 11.9 | +1.3 (−1.5 … +3.2) | 15.0 | +1.3 (−1.5 … +3.2) | 96 % | 0.32 |
| kulak | 12.0 | +1.5 (−1.3 … +3.3) | 14.7 | +1.0 (−1.8 … +2.8) | 100 % | 0.63 |
| Zipformer 640 ms | 15.8 | **+5.3** (+2.3 … +7.3) | 25.0 | **+11.3** (+8.4 … +13.3) | 0 % | 0 |

- **mihu greedy loses the closing full stop**: "… önceden gitmeniz lazım" where the beam writes "… lazım.". It
  isn't the end of the audio: 1 s and 2 s of tail padding instead of the app's 0.52 s give byte-identical texts
  (`@tail1s`, `@tail2s`), so it is the search: most likely the "." scores just below the blank on its frame and
  only the beam keeps it (not traced in the decoder). Words are almost the same (beam 0.1 points better).
- mihu writes the odd stray quote mark (`yağıyor,"İnsanlar`, `diliyorum." dedi`: 2 clips greedy, 4 with the beam).
- Casing adds 3.1 points to turbo's and kulak's WER (7.4 → 10.5, 8.9 → 12.0) and 3.9 to mihu's (8.1 → 12.0):
  kulak's capitals are as good as turbo's, mihu's a little worse (it writes "dağ gorili" for "Dağ Gorili").
- The table's 400 clips include turbo's loop (above). On the other 399, turbo makes 9.4 cased and 12.6 written, and
  every engine is behind it outside the noise: cased mihu +2.7, mihu beam +2.5, kulak +2.7, Zipformer +6.5; written
  mihu +6.4, mihu beam +2.5, kulak +2.1 (+1.3 … +3.1), Zipformer +12.5.

## Speed and memory on a Pixel 6a

Two runs of `SpeedBenchmarkService` (the app's own code, 4 threads, ONNX Runtime defaults, Turkish hint for turbo),
screen on and on the charger, engines in a shuffled order with a cool-down between, on 14 FLEURS tr_tr test clips
leveled to −25 dBFS (3 each of about 4, 5, 10 and 20 s and two of 26–28 s, the longest utterance the app decodes at
once; named `tr02-…` to `tr27-…`; the 2 s group is really 4 s). Each clip decoded once per turn, then played in
real time through a listening session (no platform AGC, so SoftAgc runs). The service runs in the phone's
foreground cpuset (cores 0–5, no Cortex-X1), so absolute times are slower than the keyboard's; ratios hold
(memory `bench-service-cpuset`). kulak ran without its card's gain (the app has none; above, it doesn't matter).
mihu ran greedy (the app's search); beam search's cost was not measured on the phone (on the host, beam 4 was as
fast as greedy: RTF 0.062 against 0.069, two busy runs).

| Engine | Load s | Own memory MB | RTF (4 / 5 / 10 / 20 / 27 s clips) | First partial s (4 / 5 / 10 / 20 / 27 s) | End of speech → text s (4 / 5 / 10 / 20 / 27 s) |
|---|---|---|---|---|---|
| Whisper turbo | 4.2 | 2,057 | 2.02 / 2.03 / 1.18 / 1.24 / 1.37 | – | 9.5 / 10.4 / 11.9 / 31.7 / 35.9 |
| mihu v2 (greedy) | 7.7 | 162 | 0.19 / 0.18 / 0.12 / 0.16 / 0.14 | 0.48 / 0.23 / 0.49 / 0.22 / 0.22 | 1.0 / 0.8 / 1.4 / 1.5 / 1.4 |
| kulak | 1.9 | 388 | 0.04 / 0.05 / 0.02 / 0.03 / 0.03 | 0.48 / 0.11 / 0.39 / 0.10 / 0.13 | 0.8 / 0.6 / 1.3 / 1.5 / 1.7 |
| Zipformer 640 ms (dropped) | 4.6 | 138 | 0.07 / 0.07 / 0.04 / 0.05 / 0.06 | 1.06 / 0.44 / 0.81 / 0.45 / 0.44 | 1.0 / 0.8 / 1.4 / 1.5 / 1.4 |

Medians over both runs (`pooled.py --groups tr02,tr05,tr10,tr20,tr27`); own memory is peak − baseline RSS of the
turn (the 27 s clips decide it for kulak and turbo, which decode whole utterances). Clip by clip against turbo
(`paired.py`, geometric means over the two runs): decode time kulak 0.02×, mihu 0.09–0.13×, the Zipformer 0.03–0.05×;
against the Zipformer, kulak 0.44–0.59× and mihu 2.0–2.9×.

- Turbo writes no partials (the app's Whisper path), so its text appears only after the decode: 36 s after the
  speaker stopped on the 27 s utterance (one clip per run timed, below).
- End of speech → text and first partial leave out three clips (`tr10-1`, `tr20-3`, `tr27-1`): their quiet tails are
  within 35 dB of the loudest frame, so the measured "end of speech" lands late and some engines' times came out
  negative. `pooled.py` now drops such a clip for every engine of that run, and `paired.py` drops it from each pair
  it is in (both crashed or skewed on them before).
- The phone's texts agree with the host's (`paired_wer.py` on the same 14 clips: turbo 0–13 % WER per length group,
  mihu 0–26, kulak 6–17, both runs identical); 14 clips are a sanity check, not an accuracy measure.
- Raw files: `2026-12-turkish-small-6a/`. The phone's own CPU probe read 294–301 ms in the service.

## Download size and output

| Engine | Files | Download | Streaming | Output |
|---|---|---|---|---|
| Whisper turbo | encoder, decoder, tokens (int8) | 1,036.6 MB | no | cased, punctuated, digits |
| mihu v2 | encoder, decoder, joiner, tokens (int8) | 71.3 MB | 320 ms chunks, live partials | cased, punctuated, numbers as words |
| kulak | encoder, decoder, joiner, tokens (int8) | 43.0 MB | no (per VAD segment, like Parakeet; partials by re-decoding) | cased, punctuated, numbers as words |
| Zipformer 640 ms | encoder, decoder, joiner, tokens (int8) | 23.5 MB | 640 ms | lower case, no punctuation, numbers as words |

Host speed, for the record only (2 decoders sharing a busy desktop CPU, 2 threads each): RTF turbo 0.35, mihu
0.06–0.07, kulak 0.008, the Zipformer 0.027. Host peak RSS of the whole harness process: turbo 2.7 GB, mihu 0.27,
kulak 0.51, the Zipformer 0.22.

## What shipping would take

- **mihu v2**: Max's yes on the mihu Community License 1.0 (data-curator's record: revenue cap, "Powered by mihu"
  on the product, no training on its outputs, and **no redistribution grant**, so the app would download from mihu's
  HF repo at a pinned revision instead of our engines repo, against D5). For its full stops, either beam search in
  `SherpaBackends` for this engine (a descriptor field; its phone cost is unmeasured, on the host it was as fast as
  greedy) or a closing mark from the cleanup. A licences-screen entry.
- **kulak**: Apache-2.0, re-hostable on the engines repo under a new tag (an upload, Max's yes). NOTICE and the
  licences screen (Apache notice + its `ATTRIBUTION.md` credits). No gain needed (above). It runs per VAD segment
  as Parakeet does: Finals at pauses, with the app's offline partial schedule while speaking (its first partial came
  0.1 s after speech started on most 6a clips, 0.4–0.5 s on the shortest).
- Either: a catalog entry and the Turkish routing in `EngineLanguages`/the recommender, after Max's pick.

## Reproduce

Phone (a debug build with `DebugEngines`' two candidates; mihu's files only ever on a test phone):

```sh
./gradlew -PabiFilters=arm64-v8a -PdebugIdSuffix=.c245 :app:assembleFdroidDebug
export ANDROID_SERIAL=<serial> PKG=app.marmalade.stt.c245
adb install -r app/build/outputs/apk/fdroid/debug/app-fdroid-arm64-v8a-debug.apk
tools/speed-bench/push-audio.sh <dir of tr*.wav + .txt>      # FLEURS tr_tr test clips, leveled to -25 dBFS RMS
MODEL_SRC=<host>:<WORK>/models tools/speed-bench/push-models.sh mihu-tr-v2-streaming-320ms kulak-tdt zipformer-tr-streaming-640ms whisper-turbo
tools/speed-bench/run.sh --ez screenOk true --el seed 1 --es language tr --es sessionClips tr --es clips <the 14 names> \
    --es engines mihu-tr-v2-streaming-320ms,kulak-tdt,zipformer-tr-streaming-640ms,whisper-turbo
python3 tools/speed-bench/pooled.py results/*.json --groups tr02,tr05,tr10,tr20,tr27
python3 tools/speed-bench/paired.py results/*.json --groups tr02,tr05,tr10,tr20,tr27
```

Host:

```sh
cd $WORK/harness-245            # a copy of tools/asr-bench one level under $WORK
../venv/bin/python -m asrbench.fetch_models --work .. mihu-tr-v2-streaming-320ms kulak-tdt zipformer-tr-streaming-640ms whisper-turbo
../venv/bin/python -m asrbench.prepare_data --work .. fleurs-tr-400
cat > jobs.txt <<'EOF'
--engine whisper-turbo fleurs-tr-400
--engine mihu-tr-v2-streaming-320ms fleurs-tr-400
--engine mihu-tr-v2-streaming-320ms --beam 4 fleurs-tr-400
--engine mihu-tr-v2-streaming-320ms --tail-padding 1.0 fleurs-tr-400
--engine mihu-tr-v2-streaming-320ms --tail-padding 2.0 fleurs-tr-400
--engine kulak-tdt fleurs-tr-400
--engine kulak-tdt --input-gain 1 fleurs-tr-400
--engine kulak-tdt --input-gain 4 fleurs-tr-400
--engine kulak-tdt --input-gain 16 fleurs-tr-400
--engine zipformer-tr-streaming-640ms fleurs-tr-400
--engine whisper-turbo --no-agc --soft-agc fleurs-tr-400
--engine mihu-tr-v2-streaming-320ms --no-agc --soft-agc fleurs-tr-400
--engine kulak-tdt --no-agc --soft-agc fleurs-tr-400
EOF
WORK=$WORK C=$WORK/results-245 JOBS=jobs.txt MOD=asrbench.queued_run P=2 MEM_BUDGET=8 \
    choom -n 500 -- nice -n 19 ./run_166.sh
commands/build-probe.sh $WORK/cmd-probe
../venv/bin/python -m asrbench.report_181 --work .. --results results-245 --probe $WORK/cmd-probe \
    --engines whisper-turbo,zipformer-tr-streaming-640ms,mihu-tr-v2-streaming-320ms,mihu-tr-v2-streaming-320ms/@beam4,kulak-tdt fleurs-tr-400
# the other runs the same way: engine/@tag (kulak-tdt/@gain1, whisper-turbo/@noagc@softagc, …)
../venv/bin/python -m asrbench.report_175 --work .. --results results-245 --join-apostrophes [--digits-only | --no-digits] \
    --runs whisper-turbo/@itn,zipformer-tr-streaming-640ms/@itn,mihu-tr-v2-streaming-320ms/@itn,mihu-tr-v2-streaming-320ms/@beam4@itn,kulak-tdt/@itn fleurs-tr-400
../venv/bin/python -m asrbench.report_245 --work .. --results results-245 \
    --runs whisper-turbo/@itn,mihu-tr-v2-streaming-320ms/@itn,mihu-tr-v2-streaming-320ms/@beam4@itn,kulak-tdt/@itn fleurs-tr-400
# 399 clips without turbo's loop: copy the result dir with that clip's line removed from every @itn file, score again
cp -r ../results-245 ../results-245-noloop && sed -i '/"9877595235399869111"/d' ../results-245-noloop/*/*@itn.jsonl
```

Since #259 the harness id `kulak-tdt` is the app's engine (the same files on engines-repo release v26, no gain);
the commands above ran what is now `kulak-tdt-hf` (the HF files at the card's gain 8): use that id to reproduce them.

Models: mihu `mihuai/turkish-stt-66m-v2` @ `e93f4b6269d2b13329e0c031c9fdb6d1f2b29e7a`, kulak `ufakai/ufakzeka-kulak`
@ `886194bb06f71460169cd741e1fd8ed515fd9d1c` (`sherpa-onnx-tdt/*.int8.onnx`); sha256 of every file in
`asrbench/engines.py` and `DebugEngines.kt`.
