# Whisper turbo's stray words at the end of long inputs (#77, November 2026)

**Question.** #73's device pass on the Pixel 6a saw two Whisper Large v3
Turbo transcripts with extra words at the end:

- **P13:** a 22.6 s FLEURS Hindi sentence (Recognition language Hindi)
  came out complete, then 「प्रवाद प्रवाद」, which isn't in the audio.
- **P17:** a 27.6 s Japanese take (one FLEURS sentence said three times,
  decoded whole by the benchmark screen) looped:
  「…昆虫学者は昆虫学者は昆虫学者は…」.

Are they still there on today's app (the loop guard of #104, the token
budgets of #54 and #108)? Are they the token budget, the tail padding, the
decode cap, or the model? And can a guard drop them without dropping
repeats people really say ("very very", 「いろいろ」, 「कभी कभी」)?

**Answer.** They are two different things, and neither is a budget problem.

- **P17 is Whisper starting over.** After the last word turbo reads the
  audio again from the top. On the FLEURS sentence behind P17 it still
  does, on the benchmark host and on the Pixel 6a. Since #104 the loop guard
  stops the loop at once and keeps its first copy, so the Final now ends
  「…使用しています。昆虫学者は」 instead of running on. The new
  `Phantoms.cutRestart` drops such an unfinished piece when it is the start
  of the decode's first sentence, but only from a decode the loop guard
  stopped (sherpa patch 0012 says so). From the text alone a restart looks
  like a sentence the speaker began before a pause or the decode cap ("I
  need milk. I" … "also need eggs"), so a decode with no loop keeps it.
  On the app's settings it changes one Final, P17's, in every set below.
- **P13 is the decode cap cutting the room's echo.** Whisper decodes
  Hindi at most 21 s at a time (#54). The clip's speech segment is 20.8 s
  with its pre-roll. Played through the phone's speaker into its own mic,
  the room's reverberation keeps Silero's segment open past the cap. The
  cut then lands in the echo after the last word, and the echo left after
  the cut was decoded on its own as the cut's "rest". Turbo writes its
  Hindi word for noise, 「प्रवाद」, for such audio (#57's noise clips), and
  on reverberant host takes of the same clip it wrote 「 . . . 」 and
  「जादे लादे ल」 for the rests. A rest is now decoded only if its loudest
  window is within 20 dB of the loudest window of the 1.5 s before the cut
  (`UtteranceCap.REST_MAX_DROP_DB`). On those takes the echo was 31–35 dB
  down. The real speech rests of long Hindi and Tamil read from 12 dB
  below to 16 dB above, so none of them changed.
- **Stray tails are rare otherwise.** Neither the host nor the 6a
  reproduced P13 from the clean clip. Turbo's 100 FLEURS Hindi Finals on the
  6a have no stray tail. A block repeated at the end of a Final that the
  reference doesn't have came up in about 18 of 7,847 Finals on the app's
  settings, mostly in languages turbo isn't offered for. The others were
  real repeats or couldn't be told from one ("Gracias, señora señora."). A
  guard on plain repeats would drop more real speech than strays, so there
  is none.

Everything below is greedy decoding of the app's int8 turbo files through
the host harness (`tools/asr-bench`: Silero, the 0.6 s pre-roll, the AGC
stand-in, `tail_paddings` 1000, the app's token budgets and loop guard; a
venv with patches 0001–0011; 0012, which only flags a decode the loop
guard stopped, for P17's check) on the benchmark host (AMD Ryzen AI Max+ 395,
AVX-512 VNNI, so exact int8), 4 threads, unless a row says otherwise.
Phone rows are the Pixel 6a through the app's own code (the debug
speed-bench service: VAD split and decode, 4 threads, Arm int8 kernels),
on a build of main from before these changes.

## Reproducing #73's clips

The clips are #73's trimmed copies (`fl-hi-t`: FLEURS hi_in test
5480881948821631080; `ja-loop`: FLEURS ja_jp test 3321843553379073107,
padded, trimmed and said three times as `ja-loop-x3`).

| Clip | Config | Host | Pixel 6a |
|---|---|---|---|
| Hindi, 23.3 s and 22.6 s | hint hi, Pause; hint hi, whole clip; Auto | complete, no stray tail; one decode of 20.1–20.8 s (under the 21 s cap) | complete, no stray tail |
| Hindi + 3.7 s of room tone, breath, taps, clicks or hum | hint hi, Pause and whole clip; SoftAgc | no stray tail; Silero opens no segment on any of them | |
| Hindi + a 2 s noise burst (pink −30/−45, hum −30, clicks −20, breath, tap) | hint hi, Pause | Silero opens no segment | |
| Japanese, 10.9 s / 12.4 s | hint ja | 「…使用しています」, no tail | 「…使用しています。昆虫学者は」 |
| FLEURS ja 3321843553379073107 | hint ja and Auto, the app's config | 「…使用しています。昆虫学者は」 | |
| Japanese three times, 25.7 s | hint ja, Pause | three clean utterances (Silero ends each at its pause) | three clean utterances |
| the same, whole clip | hint ja and Auto | three clean copies (105 tokens) | |

So P17's loop needs the whole 27.6 s take in one decode, which only the
benchmark screen did, and #104's guard stops it there now. The leftover
first copy, a restart, is what remains, on both CPUs.

## P13: the cap and the room

`--max-decode` moves the cap; a cap a little under the segment's length
stands in for a segment the room's echo has made a little longer:

| Hindi 22.6 s clip, SoftAgc, before #77 | Decodes | What turbo wrote for the part after the cut |
|---|---|---|
| cap 21 s (the app's) | 20.8 s | (no cut) |
| cap 20.5 s | 20.4 s + 0.09 s at −49.7 dBFS | 「अब दो」 |
| cap 20 s | 18.6 s + 1.8 s | 「प्रतिबंधर लगाया है।」 (the cut splits प्रतिबंध, #54's known cost) |

Then without the stand-in: the clip through a phone-speaker band-pass
(200–7000 Hz), convolved with synthetic room responses (reverberation time
0.2, 0.3, 0.5 and 0.8 s, three seeds each) and −55 dBFS room tone, at the
app's 21 s cap (`repro77-hirev`, `asrbench/report_77.py rests`):

| Level path | Takes cut at the cap | Rests decoded before #77 | What turbo wrote for them | Rests decoded now |
|---|---|---|---|---|
| AGC stand-in (a phone with a platform AGC) | 12 of 12 | 0 (all near-silent, −51 to −53 dBFS) | | 0 |
| no AGC, SoftAgc (the Pixel 6a: no platform AGC) | 12 of 12 | 3 (−49.4 to −49.6 dBFS) | 「a. . . . . . . . .」 twice, 「जादे लादे ल」 | 0 |

The rests sit right at the near-silence line (−50 dBFS before any gain),
so whether one is decoded comes down to a fraction of a dB. Every one is
far below the speech before the cut:

| Rests (`--decode-all-rests` runs) | Rest's loudest window − the loudest window of the 1.5 s before the cut |
|---|---|
| reverberant Hindi takes (24, both level paths) | −31.0 to −35.1 dB (6 are blank, −80 dB and below) |
| speech: FLEURS Hindi pairs, 11–35 s (13 with speech, AGC stand-in; 16 with SoftAgc) | −1.6 to +16.3 dB |
| speech: FLEURS Tamil pairs, 10–72 s (5; 9 with SoftAgc) | −11.8 to +4.7 dB |

Hence the 20 dB line. RMS over the whole rest, against the whole part
before the cut, separates them worse: a Hindi rest of 2.4 s whose speech
is one phrase read 14.7 dB down (its second and a half of quiet counts
too), and a Tamil pair whose second recording is 30 dB quieter than its
first read 26 dB down while being plain speech (loudest windows: −0.9 dB).

「प्रवाद」 itself is turbo's Hindi noise word: on #57's noise clips with
the Hindi hint it wrote 「प्रवाद」 ×7 on −30 dBFS hum, ×4 on −30 dBFS pink
noise and on a −40 dBFS breath, ×2 on another breath. #57's phantom table
counted each number of copies as a different text, so none reached its
3-clip rule; counted as one word (#159), it is on 6 clips, a loop cut
short included. Since #160 the app lists it (Hindi, strict tier), and since
#158 Tap stop checks each utterance before joining it to the speech. Neither
is what fixes P13: the strict tier acts only on silent audio (below
−58 dBFS); the rest rule (`UtteranceCap.REST_MAX_DROP_DB`) does.

### The rest rule's effect

Paired, every set run with `--decode-all-rests`, so "before" puts the
rests only the level rule skips back where they were decoded:

| Set | Level path | Clips | Rests | Decoded before | Decoded now | Error | Before | After | Difference (95 %) |
|---|---|---|---|---|---|---|---|---|---|
| reverberant Hindi takes | AGC stand-in | 12 | 12 | 0 | 0 | WER | 58.33 | 58.33 | +0.00 |
| | SoftAgc | 12 | 12 | 3 | 0 | WER | 59.48 | 58.05 | −1.44 (−3.45 … +0.00) |
| FLEURS hi | AGC stand-in | 100 | 2 | 1 | 1 | WER | 30.84 | 30.84 | +0.00 |
| FLEURS hi pairs, 11–35 s | AGC stand-in | 50 | 17 | 13 | 13 | WER | 31.46 | 31.46 | +0.00 |
| | SoftAgc | 50 | 19 | 15 | 15 | WER | 34.19 | 34.19 | +0.00 |
| FLEURS ta pairs, 10–72 s (hint ta) | AGC stand-in | 50 | 5 | 5 | 5 | CER | 38.67 | 38.67 | +0.00 |
| | SoftAgc | 50 | 9 | 9 | 9 | CER | 36.99 | 36.99 | +0.00 |
| AMI long turns | both | 200 | 0 | | | WER | 18.82 / 18.51 | same | +0.00 |

Every rest with speech in it is still decoded; only the three echo rests
went. The reverberant takes' WER is high because the synthetic rooms are
harsh; the point is the rests.

## P17: Whisper starting over

`Phantoms.cutRestart` (per Whisper decode, before Tap stop or End word
join utterances, and only when the loop guard stopped the decode;
`asrbench/restart.py` ports it): when the text ends in an unfinished piece
(a letter, mark, digit or comma last) after a sentence end (`.!?।。！？`), and that piece
is the beginning of the text's first sentence, or that beginning repeated,
the piece goes. Words compare as the phantom lists compare phrases (case
and punctuation aside), whole words only; text with Chinese, Japanese,
Thai, Lao, Khmer or Burmese in it compares by characters, at least two.

What it keeps: a piece ending in punctuation (a sentence Whisper meant,
"I hate him. I hate him.", 「كيف حالك؟」, "I went…"), the whole first sentence again, a piece that
isn't the first sentence's start ("…good. Very very"), a word cut short
("Sundarbans is big. Sundar"), one character (「私は…。私」). What it can't
tell from a restart: a speaker who really says the first sentence's opening
words again at the very end and stops there (「いろいろ考えました。いろいろ」
loses its last 「いろいろ」). That is why it waits for the loop guard: a
decode that ends on such words without a loop keeps them. An earlier
version without that condition, reviewed before merge, would have cut "I"
from "I need milk. I" before a pause, and the start of every sentence that
a decode cap cut (`cutAtCap` cuts inside speech).

Patch 0012 sets the result's `event` to `loop` when the guard stopped the
decode. With it, P17's decode is flagged and trimmed on the host (FLEURS ja
3321843553379073107: 「…使用しています。」), and the two Croatian
restarts below, which turbo wrote once with no loop, are left alone.

Paired over the app's settings (the baselines run with the model's own
text, each Final then put through the rule without the loop condition, an
upper bound; the one Final it changes is P17's, which the loop guard
stopped):

| Set | Clips | Finals | Changed | Error | Before | After | Difference (95 %) |
|---|---|---|---|---|---|---|---|
| FLEURS hi | 100 | 103 | 0 | WER | 30.84 | 30.84 | +0.00 |
| FLEURS hi pairs, 11–35 s | 50 | 74 | 0 | WER | 31.46 | 31.46 | +0.00 |
| FLEURS ja | 200 | 233 | 1 | CER | 6.22 | 6.17 | −0.05 (−0.15 … +0.00) |
| Kokoro Speech Dataset ja | 200 | 209 | 0 | CER | 18.85 | 18.85 | +0.00 |
| FLEURS en | 200 | 202 | 0 | WER | 5.92 | 5.92 | +0.00 |
| FLEURS es / de / fr | 50 each | 152 | 0 | WER | 1.99 / 4.15 / 6.23 | same | +0.00 |
| FLEURS zh | 100 | 103 | 0 | CER | 10.79 | 10.79 | +0.00 |
| FLEURS ar | 100 | 100 | 0 | WER | 9.89 | 9.89 | +0.00 |
| FLEURS vi | 100 | 127 | 0 | WER | 10.19 | 10.19 | +0.00 |
| FLEURS ko | 100 | 100 | 0 | CER | 4.31 | 4.31 | +0.00 |
| LibriSpeech test-other | 200 | 202 | 0 | WER | 5.80 | 5.80 | +0.00 |
| disfluent dictation (`disfl`) | 250 | 251 | 0 | WER | 8.79 | 8.79 | +0.00 |
| AMI ihm / multi-sentence turns | 200 each | 478 | 0 | WER | 18.57 / 18.83 | same | +0.00 |
| Auto: FLEURS hi / ja / en / es / zh / ko / ar / vi | 100–200 | 1,018 | 1 (ja) | | | | ja −0.05, others +0.00 |

Hindi CER is unchanged too (11.68 and 12.84). Over every turbo result on
the benchmark host with the app's settings (96 runs, these included,
11,197 Finals) the rule without the loop condition cut five pieces:
「昆虫学者は」 from the Japanese clip in three runs, and two Croatian
restarts ("…stanovnika. Apija", "…park Sundarbans. Sundarbans") that patch
0012 shows weren't loops, so the app keeps them. The disfluency, AMI and LibriSpeech sets hold
the real repeats that a plain repeat guard would cut: "I hate him. I hate
him.", "Yeah, that one, that one.", "Yeah, yeah, yeah.", "I do too. I do
too."; none changed.

## On the Pixel 6a

The 6a ran FLEURS Hindi and #73's clips through the app's own code on a
build of main from before these changes (text only, so neither fix is in
it):

| Set | Clips | Stray tail | Host → 6a, paired (95 %) |
|---|---|---|---|
| FLEURS hi, hint hi | 100 (103 utterances) | none | WER 30.84 → 31.17, +0.33 (−0.61 … +1.25); CER 11.68 → 11.75 |
| `ja-loop`, `ja-loop-pad` | 2 | 「…使用しています。昆虫学者は」, as on the host | |
| `ja-loop-t`, `ja-loop-x3` | 2 | none | |

So the restart is the model's on both CPUs, and the 6a's int8 kernels
change 86 of the 100 Hindi texts slightly without moving WER. A run of the
200 FLEURS ja clips on the 6a was cut short when the phone dropped off
adb; it isn't here.

## Reproduce

On a host with the harness (`tools/asr-bench/README.md`), a venv built with
patches 0001–0012 (`setup.sh`; the restart trim needs 0012's loop flag, so
since #159 a Whisper run refuses a build without it):

```
# Baselines with the model's own text (before #77's restart trim):
python -m asrbench.run --work $WORK --engine whisper-turbo --results results-77 --threads 4 \
    --no-restart-trim fleurs-hi fleurs-hi-pairs fleurs-ja fleurs-en ...
python -m asrbench.run ... --no-restart-trim --auto fleurs-hi fleurs-ja ...
python -m asrbench.report_77 restart --work $WORK --results results-77 --tag @norestart fleurs-hi ...

# Cut rests, decoding also the ones only the level rule skips:
python -m asrbench.run --work $WORK --engine whisper-turbo --results results-77r --threads 4 \
    --decode-all-rests [--no-agc --soft-agc] fleurs-hi fleurs-hi-pairs ami-long
python -m asrbench.run ... --decode-all-rests [--no-agc --soft-agc] --hint ta fleurs-ta-pairs
python -m asrbench.report_77 rests --work $WORK --results results-77r --tag @allrests fleurs-hi ...
python -m asrbench.report_77 rests ... --tag @hint-ta@noagc@softagc@allrests --cer fleurs-ta-pairs
```

The restart baselines came from a harness copy before `--no-restart-trim`
existed, so their files carry no `@norestart` tag; the rest runs were
renamed to the `@allrests` tag added since. The reverberant takes
were made from `fl-hi-t` by convolution as described above; the
`repro77-*` manifests aren't in `prepare_data`.
