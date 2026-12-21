# Voice isolation: VoxLock's distilled students and Alkove Focus, November 2026 (#186)

Does a cheaper voice isolator fix what stopped VoxLock (#165)? The aim: keep the phone owner's voice, remove
other people talking, in real time on a Pixel 6a next to the speech model, without hurting clean or road-noise
dictation. A survey of open voice-isolation models (November 2026) picked two candidates: **x7-longcall**, a
distilled VoxLock student (YamiSukkehirho/voxlock-distill, Apache-2.0), and **Alkove Focus**
(alkove-focus-1-preview, Apache-2.0, on its own Rust engine). This bench repeats #165/#166 on the same cells and
pipeline, with and without DeepFilterNet3 at 6 dB after the isolator. It compares against three baselines:
today's shipped pipeline (`today`: SoftAgc, no DF3), DF3 at 6 dB (the English default once DF3's model ships,
#169), and VoxLock.

**Answers:**

- **x7-longcall matches VoxLock's quality at about a seventh of its cost.** On Parakeet Ultra it is within a
  point of VoxLock in nearly every cell.
  - With a second talker as loud as the user, WER drops 75.6 → 65.2 % (VoxLock 61.0 %).
  - In AMI meetings with colleagues 10 dB under the user, it drops 58.7 → 25.8 % (VoxLock the same), and the
    colleagues' leaked words drop from 113 to 34 per minute.
  - With a TV at 0 dB, 32.4 → 24.1 %.
  - The q8-mlp file and the x5 student behave the same.
- **It doesn't have VoxLock's telephone loss.** On Krisp's telephone-band recordings VoxLock still deletes
  words (Ultra +12.1 points, deletions 1.7 → 14.4 %); x7-longcall is at +1.0 (deletions 2.7 %).
- **It runs in real time on a Pixel 6a with room to spare:** 12 % of one core alone and 24 % beside a continuous
  decode (VoxLock: 83 % and 140 %). With DF3 after it (7–17 % beside a decode, #166), the pair takes about a
  third of one core.
- **It shares VoxLock's other weaknesses**, since it uses the same locking rule:
  - It is worse in steady noise: road at 5 and 0 dB +2.3 points, fan +1.5 (Ultra, against today).
  - It never locks on 16 % of clean dictations (too short). Those clips pass through unchanged, so they lose
    nothing.
  - With an equally loud second talker it locks onto the wrong voice in 53 % of clips. Even so, that cell is
    10.5 points better overall.
  - It is worse in other languages with road noise: German +7.7, Spanish +2.9 and Italian +2.1 at 5 dB. VoxLock
    is worse there too (German +13.2). Clean German, Spanish, French and Italian are unchanged.
- **DF3 after x7-longcall doesn't remove its cost in steady noise; it only hides it against today.**
  - Against today, x7-longcall + DF3 is level in road noise (5 dB +1.1, 0 dB +0.4, neither significant) and
    better with fan (−3.5) and kitchen (−5.5).
  - Against DF3 alone, which the app will run by default for English, adding x7-longcall still costs 1.6–3.2
    points (▲) with road noise at 5 and 0 dB, fan, kitchen and a room with road noise.
  - It keeps the voice gains: TV 0 dB −4.3, talker 10 dB −3.8, meetings −32.4 and −12.5 against DF3 alone.
    Talker 5 and 0 dB are −4.4 and −4.3 but not significant on Ultra; they are significant on 110M (−14.5,
    −10.4) and on Whisper turbo (−7.0, −12.1).
- **A voice sample taken elsewhere works far better with x7-longcall than with VoxLock** (room +4.5 against
  +19.6, room with road noise +7.5 against +33.1). With a loud second talker it is as good as VoxLock with a
  sample (75.6 → 14.7 %, VoxLock 14.2 %). It would need a stored voice sample, which is biometric and not
  approved (#165).
- **Alkove Focus doesn't fit dictation.**
  - Without a print, it is the best of all in AMI meetings (Ultra −38.5 and −15.9 points; 10 and 0.4 leaked
    words per minute).
  - But it removes the user's own speech whenever that is reverberant or noisy: room +16.3 points, room with
    road noise +23.8, road 0 dB +7.9, fan +11.7, TV 0 dB +9.5, FLEURS +3.3. Its card warns about this: close
    microphones only.
  - Its live learn mode needs about 6 s of speech, so it never gets a print on two thirds of dictations. With a
    loud second talker it learns that talker's voice in 88 % of the clips where it learns a print (65 % of all
    clips).
  - With an 8 s print it is clearly weaker than x7-longcall with a 3 s sample (talker 0 dB −29.0 against −61.0;
    room +9.7 against +4.5).
  - On the phone it costs the same as x7-longcall (10 % alone, 22 % beside a decode), and it would add a second
    inference runtime.
- **The end of dictation improves as with VoxLock.**
  - With a TV at 5 dB or a second talker, today 54–78 % of dictations never end by themselves (Pause 1.2 s). With
    x7-longcall it is 5–24 %, and the median end comes 1.3–1.7 s after the speech instead of 2.6–2.8 s.
  - In steady noise it ends a little sooner too.

## Recommendation

| candidate | verdict | notes |
|---|---|---|
| **x7-longcall int8 + DF3 6 dB, live** | **ship as an opt-in toggle, English only** | Large gains when other people talk (meetings, a TV, a second voice), no telephone loss, about a third of a 6a core with DF3. It costs 2–3 points in steady road, fan and kitchen noise compared with DF3 alone, so off by default, for users who dictate with others around. English only until the non-English road loss is understood. After one live-mic check (below). |
| x7-longcall int8 alone | don't (use it with DF3) | Road and fan noise worse than today without DF3. |
| x7-longcall q8-mlp, x5 | don't | Same quality as x7-longcall int8, and slower on the 6a (17 and 23 % against 12 %). |
| x7-longcall with a voice sample | needs a decision on stored voice samples | As good as VoxLock with a sample with a loud second talker, and works in rooms, but needs a stored voice sample, which is biometric. |
| VoxLock | drop | x7-longcall does the same at a seventh of the cost, without the telephone loss. |
| Alkove Focus, any mode | drop | Removes the user's own speech in rooms and noise; learn mode is too slow for dictation; no cost advantage. Worth another look at 1.0 for headset meetings. |

**What the toggle would do (no app change made here):**

- A switch, off by default, for English; its wording and place go through the design lab.
- The engine runs x7-longcall int8 after SoftAgc and before DF3 and Silero, in 96 ms chunks on its own thread.
- Audio passes through until 3 s of speech have been heard. That speech becomes the voice to keep, held in
  memory for the session only and never stored.
- It ships two files, `chunk_int8.onnx` (15.7 MB) and `enroll.onnx` (16.7 MB). They run on the app's ONNX
  Runtime 1.28 as they are. Credits are below.

**Before it ships:**

- A live-mic pass on the 6a. Injected audio skips the platform's noise suppressor and echo canceller (#134), as
  #165's limits noted.
- A look at why non-English road noise loses more than English. The model and its enrolment network are trained
  on English only. FLEURS clips are short, so the lock comes late in them, but clean FLEURS is unchanged.
- Worth trying first: lock on DF3's output (DF3 before x7-longcall instead of after). In road noise at 0 dB, 44 %
  of locks take the noise for the voice, which is where the road loss comes from. Not benched here.
- The Krisp office and call-centre sets, if their download is approved (below). The AMI meetings stand in for
  them here, and x7-longcall matches VoxLock there.

## Parakeet Ultra (the default engine)

Δ WER points against today's pipeline (`today`, its own WER in the first row); ▲/▼: the 95 % paired bootstrap
interval excludes 0 (▲ worse). 200 clips per English cell, 124 AMI meeting windows per meeting cell, 63 Krisp
telephone recordings, 150 SVQ clips, 100 FLEURS-en, 50 per language cell. Every cell and engine:
[2026-11-voice-isolation-tables.md](2026-11-voice-isolation-tables.md).

| candidate | clean | road 5 | road 0 | fan 0 | kitchen 0 | TV 0 | talker 10 | talker 5 | talker 0 | room | room+road 10 | meet 10 | meet 20 | Krisp tel. | SVQ + TV | FLEURS | de road 5 | es road 5 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| today (WER %) | 5.25 | 8.73 | 15.33 | 17.58 | 21.10 | 32.44 | 12.95 | 23.86 | 75.64 | 7.30 | 16.06 | 58.68 | 30.60 | 5.51 | 21.99 | 5.82 | 12.26 | 5.10 |
| DF3 6 dB | -0.15 | -0.79 ▼ | -2.84 ▼ | -5.30 ▼ | -7.09 ▼ | -7.47 ▼ | +0.44 | -0.03 | -7.06 ▼ | +0.12 | -1.76 ▼ | +0.32 | +0.79 | +0.17 | -0.93 | +0.40 | -1.60 ▼ | -0.08 |
| VoxLock | -0.09 | +3.02 ▲ | +2.64 ▲ | +2.49 ▲ | -0.03 | -8.12 ▼ | -3.31 ▼ | -4.16 | -14.60 ▼ | +0.12 | +1.41 ▲ | -32.91 ▼ | -10.89 ▼ | +12.06 ▲ | -3.26 | +0.13 | +13.18 ▲ | +1.67 ▲ |
| VoxLock + DF3 | -0.03 | +1.67 | +0.85 | -2.20 | -5.30 ▼ | -11.46 ▼ | -3.02 ▼ | -5.16 ▼ | -15.74 ▼ | +0.18 | +0.29 | -32.45 ▼ | -10.77 ▼ | +10.03 ▲ | -4.29 ▼ | +0.62 ▲ | +12.17 ▲ | +1.51 |
| **x7-longcall** | -0.29 ▼ | +2.29 ▲ | +2.34 ▲ | +1.49 ▲ | -0.09 | -8.38 ▼ | -3.28 ▼ | -3.40 | -10.46 ▼ | +0.12 | +1.00 | -32.85 ▼ | -11.84 ▼ | +0.97 | -3.73 ▼ | +0.18 | +7.72 ▲ | +2.93 ▲ |
| **x7-longcall + DF3** | -0.09 | +1.11 | +0.38 | -3.46 ▼ | -5.45 ▼ | -11.72 ▼ | -3.34 ▼ | -4.40 | -11.34 ▼ | +0.15 | -0.09 | -32.11 ▼ | -11.72 ▼ | +0.80 ▲ | -3.45 ▼ | +0.44 | +6.05 ▲ | +3.26 ▲ |
| x7-longcall q8-mlp | -0.23 ▼ | +2.32 ▲ | +2.40 ▲ | +1.49 ▲ | +0.12 | -8.29 ▼ | -3.28 ▼ | -3.69 | -10.29 ▼ | +0.12 | +1.20 ▲ | -32.91 ▼ | -12.18 ▼ | +1.14 ▲ | -3.36 ▼ | +0.13 | +8.48 ▲ | +3.01 ▲ |
| x5 | -0.06 | +2.46 ▲ | +2.58 ▲ | +1.58 ▲ | -0.35 | -8.44 ▼ | -3.37 ▼ | -5.10 ▼ | -12.49 ▼ | +0.29 | +1.41 ▲ | -30.56 ▼ | -10.39 ▼ | +2.29 ▲ | -4.66 ▼ | +0.31 | +8.48 ▲ | +3.35 ▲ |
| VoxLock, sample | +0.09 | +4.13 ▲ | +8.47 ▲ | +15.97 ▲ | +1.64 | -18.67 ▼ | -5.28 ▼ | -14.45 ▼ | -61.49 ▼ | +19.64 ▲ | +33.12 ▲ | – | – | – | – | – | – | – |
| x7-longcall, sample | -0.18 | +1.29 ▲ | +2.34 ▲ | +2.93 ▲ | -1.23 | -18.20 ▼ | -5.10 ▼ | -12.87 ▼ | -60.99 ▼ | +4.54 ▲ | +7.50 ▲ | – | – | – | – | – | – | – |
| Alkove, no print | +0.26 | +3.96 ▲ | +7.88 ▲ | +11.69 ▲ | +5.48 ▲ | +9.50 ▲ | -0.97 | +3.05 | -5.42 | +16.32 ▲ | +23.83 ▲ | -38.53 ▼ | -15.90 ▼ | +1.88 ▲ | -5.03 ▼ | +3.33 ▲ | +8.73 ▲ | +2.34 ▲ |
| Alkove, learn | +0.26 | +3.96 ▲ | +7.88 ▲ | +11.69 ▲ | +5.01 ▲ | +9.50 ▲ | -0.97 | +3.05 | -5.33 | +16.32 ▲ | +23.80 ▲ | -29.19 ▼ | -14.51 ▼ | +1.90 ▲ | -5.03 ▼ | +3.33 ▲ | +8.48 ▲ | +2.34 ▲ |
| Alkove, learn + DF3 | +0.59 ▲ | +4.72 ▲ | +8.73 ▲ | +13.19 ▲ | +6.01 ▲ | +8.12 ▲ | -0.32 | +4.02 ▲ | -5.89 | +16.82 ▲ | +24.65 ▲ | -28.42 ▼ | -13.59 ▼ | +2.85 ▲ | -5.50 ▼ | +5.15 ▲ | +8.98 ▲ | +2.51 ▲ |
| Alkove, 8 s print | +0.91 ▲ | +2.99 ▲ | +6.51 ▲ | +5.69 ▲ | +2.32 | +2.17 | -3.34 ▼ | -4.02 ▼ | -29.04 ▼ | +9.73 ▲ | +14.83 ▲ | – | – | – | – | – | – | – |

Cells: road, fan, kitchen and TV noise at an SNR in dB; "talker", a second LibriSpeech voice at that SNR; "room",
a reverberant room; "meet", one AMI participant's headset with the others' real speech through a room, 10 or 20 dB
under them; "Krisp tel.", Krisp's real telephone-band recordings with a background talker; SVQ, real phone
recordings with a podcast or TV playing; FLEURS, real quiet speech in English, German and Spanish. Quiet speech
(−45 dBFS), clean French and Italian, and Italian and French with road noise are in the full tables. Sample and
print rows exist only where the same speaker has another clip (the 200-clip base set).

**Against VoxLock directly** (x7-longcall minus VoxLock, Ultra): within a point in every English cell but two.
Talker 0 dB is +4.1, not significant: VoxLock holds an equally loud second voice back a little better (leaked words
per utterance 1.91 against 2.26). The telephone recordings are −11.1 ▼. x7-longcall is also significantly better
on clean speech (−0.2) and in meetings at 20 dB (−1.0), and with German road noise (−5.5). x7-longcall + DF3 is
significantly better than VoxLock alone with road noise at 5 and 0 dB, fan, kitchen and TV at 0 dB, and level with
it in the voice cells.

### Against DF3 at 6 dB (Parakeet Ultra)

DF3 at 6 dB is the app's English default once its model ships (#169), so this is what turning the toggle on would
change. Δ WER points against `df3-al6` (its own WER in the first row).

| candidate | clean | road 5 | road 0 | fan 0 | kitchen 0 | TV 0 | talker 10 | talker 5 | talker 0 | room+road 10 | meet 10 | meet 20 | Krisp tel. | SVQ + TV | de road 5 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| DF3 6 dB (WER %) | 5.10 | 7.94 | 12.49 | 12.28 | 14.01 | 24.97 | 13.39 | 23.83 | 68.58 | 14.30 | 59.00 | 31.40 | 5.68 | 21.06 | 10.66 |
| VoxLock + DF3 | +0.12 ▲ | +2.46 ▲ | +3.69 ▲ | +3.11 ▲ | +1.79 ▲ | -3.99 ▼ | -3.46 ▼ | -5.13 ▼ | -8.68 | +2.05 ▲ | -32.77 ▼ | -11.57 ▼ | +9.85 ▲ | -3.36 | +13.77 ▲ |
| **x7-longcall + DF3** | +0.06 | +1.91 ▲ | +3.22 ▲ | +1.85 ▲ | +1.64 ▲ | -4.25 ▼ | -3.78 ▼ | -4.37 | -4.28 | +1.67 ▲ | -32.43 ▼ | -12.52 ▼ | +0.62 ▲ | -2.52 | +7.64 ▲ |
| Alkove learn + DF3 | +0.73 ▲ | +5.51 ▲ | +11.58 ▲ | +18.49 ▲ | +13.10 ▲ | +15.59 ▲ | -0.76 | +4.04 ▲ | +1.17 | +26.41 ▲ | -28.74 ▼ | -14.39 ▼ | +2.68 ▲ | -4.57 ▼ | +10.58 ▲ |

On 110M the same comparison gives x7-longcall + DF3 road 5/0 dB +2.9 and +2.0, fan +2.2, kitchen +1.8 (▲),
talker 10/5/0 dB −5.5, −14.5, −10.4, meetings −21.3 and −5.4 (▼); on Whisper turbo road 0 dB +2.8 ▲, talker 5 and
0 dB −7.0 and −12.1, meetings −25.2 (▼).

### Background words leaked (Parakeet Ultra)

| candidate | talker 10 | talker 5 | talker 0 | meet 10 | meet 20 |
|---|---|---|---|---|---|
| today | 0.78 | 1.42 | 3.14 | 112.9 | 44.0 |
| DF3 6 dB | 0.85 | 1.48 | 3.09 | 114.9 | 42.4 |
| VoxLock | 0.37 | 0.72 | 1.91 | 29.1 | 14.9 |
| **x7-longcall** | 0.33 | 0.81 | 2.26 | 34.4 | 15.0 |
| **x7-longcall + DF3** | 0.32 | 0.80 | 2.29 | 30.3 | 20.2 |
| x7-longcall, sample | 0.15 | 0.29 | 0.36 | – | – |
| Alkove, no print | 0.34 | 1.24 | 2.60 | 10.1 | 0.4 |
| Alkove, learn | 0.34 | 1.24 | 2.60 | 39.4 | 3.8 |
| Alkove, 8 s print | 0.17 | 0.76 | 1.55 | – | – |

Talker cells: words the second talker said that appear in the transcript, per utterance. Meetings: words of
Finals inside stretches where only someone else speaks, per minute of that audio.

### Deleted words and clipped ends (Parakeet Ultra)

Deletions % of reference words / last word deleted % / first word deleted %.

| candidate | clean | road 0 | talker 0 | room | meet 20 | Krisp tel. |
|---|---|---|---|---|---|---|
| today | 1.5 / 2 / 2 | 9.2 / 15 / 10 | 5.6 / 18 / 0 | 2.8 / 8 / 2 | 4.2 / 10 / 6 | 1.7 / 0 / 10 |
| DF3 6 dB | 1.4 / 2 / 2 | 5.4 / 10 / 4 | 6.8 / 17 / 2 | 3.0 / 7 / 2 | 4.4 / 11 / 6 | 1.6 / 3 / 6 |
| VoxLock | 1.5 / 2 / 2 | 11.1 / 18 / 10 | 6.7 / 22 / 1 | 2.9 / 9 / 2 | 6.4 / 20 / 6 | 14.4 / 25 / 11 |
| **x7-longcall** | 1.4 / 2 / 2 | 11.4 / 16 / 10 | 6.9 / 18 / 2 | 2.9 / 9 / 2 | 5.5 / 18 / 6 | 2.7 / 6 / 10 |
| **x7-longcall + DF3** | 1.3 / 2 / 2 | 8.5 / 12 / 4 | 6.4 / 16 / 0 | 2.8 / 6 / 2 | 5.4 / 19 / 6 | 1.8 / 2 / 8 |
| Alkove, no print | 1.6 / 3 / 2 | 11.8 / 24 / 12 | 6.5 / 20 / 2 | 17.3 / 30 / 4 | 7.7 / 23 / 13 | 3.5 / 3 / 10 |

In meetings every isolator cuts the user's last word more often (10 → 16–23 %): after a pause in which only the
colleagues spoke, the user's quiet last words are suppressed with them.

### Locking (live mode)

Never locked % / locked mostly on something other than the user % / median time to lock, s. VoxLock and its
students share the rule (3 s of speech, judged on the input alone), so they lock identically. For Alkove learn:
when its first print was ready, and whose voice its windows held.

| model | clean | quiet | room | road 5 | road 0 | fan 0 | TV 0 | talker 10 | talker 5 | talker 0 | meet 10 | meet 20 | Krisp tel. | FLEURS |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| VoxLock family | 16 / 0 / 4.0 | 6 / 0 / 4.0 | 26 / 0 / 4.0 | 26 / 0 / 4.5 | 36 / 44 / 4.7 | 68 / 24 / 6.6 | 0 / 54 / 5.0 | 0 / 0 / 3.8 | 0 / 0 / 3.8 | 0 / 53 / 3.7 | 0 / 10 / 4.3 | 0 / 0 / 4.4 | 0 / 0 / 4.7 | 0 / 0 / 4.2 |
| Alkove learn | 66 / 0 / 6.9 | 65 / 0 / 6.9 | 74 / 0 / 7.0 | 67 / 0 / 6.9 | 69 / 44 / 7.0 | 72 / 36 / 7.0 | 53 / 83 / 6.4 | 62 / 0 / 6.6 | 46 / 1 / 6.7 | 26 / 88 / 6.7 | 14 / 2 / 7.4 | 15 / 0 / 7.4 | 0 / 0 / 8.3 | 30 / 0 / 7.6 |

The locking matches #165's: road noise at 0 dB and TV at 0 dB are taken for the voice in about half of the
locks, and with fan noise at 0 dB it mostly never locks. When it locks on the noise, it passes the noise and
harms the speech, which is where the road loss comes from. Alkove's learner is slower (about 7 s) and, with a
loud second talker, learns that talker.

## Other engines

**Parakeet 110M** agrees with Ultra. x7-longcall: talker 10/5/0 dB −4.7, −13.6, −12.0; meetings −22.3 and −7.5;
TV 0 dB −5.2 (all ▼); road 5/0 dB +2.9 and +1.5, fan +1.7 (▲); telephone +1.0 (VoxLock +12.3 ▲). With DF3 after
it, road 0 dB −1.1 (not significant) and fan −3.0 ▼, but road 5 dB stays +2.4 ▲. Alkove without a print: clean +1.9 ▲, room +18.7,
road 0 dB +9.4, fan +16.4 ▲, meetings −25.3 and −8.8 ▼.

**Whisper turbo** (seven candidates, ten cells): x7-longcall −12.5 and −11.4 with a talker at 5 and 0 dB, −26.6 in
meetings at 10 dB (VoxLock −11.6, −14.4, −28.6), +2.1 at road 0 dB (VoxLock +2.3). With DF3 after it: road 0 dB
+0.5 (not significant), voice gains kept, Spanish road noise +3.5 ▲. It is within about 3 points of VoxLock in every
cell, none significant. Alkove without a print: road 0 dB +10.0, room +18.0, FLEURS +3.1 ▲; meetings −30.9 ▼.

## End of dictation

The gate: Silero and Smart Turn on the cleaned stream, 200 base clips per cell with 5 s of the condition after the
speech. Each cell: early ends % / missed ends % / late ends % / median end latency, s, with Pause 1.2 s (the app's
default). Smart Normal and Smart Quick are in the full tables.

| candidate | clean | road 0 | TV 5 | fan 0 | talker 10 | talker 5 | talker 0 | room+road 10 | FLEURS |
|---|---|---|---|---|---|---|---|---|---|
| today | 3 / 0 / 0 / 1.25 | 4 / 6 / 14 / 1.60 | 0 / 78 / 12 / 2.60 | 4 / 3 / 9 / 1.52 | 0 / 59 / 24 / 2.78 | 1 / 57 / 26 / 2.82 | 0 / 54 / 30 / 2.62 | 4 / 6 / 20 / 1.72 | 2 / 0 / 0 / 1.25 |
| DF3 6 dB | 3 / 0 / 1 / 1.24 | 3 / 3 / 10 / 1.42 | 1 / 59 / 17 / 1.96 | 2 / 0 / 14 / 1.52 | 1 / 52 / 26 / 2.77 | 1 / 53 / 30 / 2.92 | 0 / 50 / 32 / 2.84 | 2 / 2 / 27 / 1.79 | 1 / 1 / 0 / 1.26 |
| VoxLock | 3 / 0 / 0 / 1.24 | 6 / 4 / 6 / 1.48 | 1 / 6 / 26 / 1.56 | 6 / 4 / 6 / 1.45 | 1 / 4 / 13 / 1.25 | 2 / 10 / 11 / 1.26 | 4 / 16 / 17 / 1.28 | 4 / 4 / 8 / 1.53 | 3 / 2 / 0 / 1.20 |
| **x7-longcall** | 3 / 0 / 0 / 1.24 | 6 / 3 / 6 / 1.50 | 0 / 5 / 28 / 1.67 | 6 / 4 / 5 / 1.48 | 1 / 6 / 12 / 1.26 | 2 / 12 / 12 / 1.26 | 3 / 24 / 22 / 1.45 | 5 / 4 / 8 / 1.58 | 4 / 3 / 0 / 1.20 |
| **x7-longcall + DF3** | 3 / 0 / 0 / 1.25 | 6 / 1 / 6 / 1.29 | 2 / 8 / 18 / 1.35 | 4 / 2 / 8 / 1.40 | 2 / 5 / 14 / 1.28 | 2 / 12 / 15 / 1.26 | 4 / 24 / 22 / 1.44 | 4 / 3 / 11 / 1.43 | 2 / 2 / 0 / 1.36 |
| Alkove, no print | 3 / 0 / 0 / 1.23 | 6 / 5 / 2 / 1.20 | 6 / 6 / 14 / 1.42 | 8 / 7 / 0 / 1.20 | 4 / 8 / 18 / 1.38 | 4 / 26 / 25 / 1.62 | 2 / 42 / 26 / 2.21 | 14 / 14 / 1 / 1.16 | 25 / 23 / 0 / 1.20 |

- With x7-longcall, a TV or a second voice no longer keeps the dictation open (TV 5 dB: 78 → 5 % never end; talker
  10 dB: 59 → 6 %). With a TV more dictations end late while it learns the voice (12 → 28 %), as with VoxLock;
  with a second talker, fewer do (24–30 → 12–22 %).
- In road noise it adds a couple of early ends (4 → 6 %), as VoxLock does; DF3 after it ends dictations sooner
  (median 1.60 → 1.29 s).
- Alkove ends dictations early in a reverberant room (14 %) and shows the FLEURS artefact #166 found with
  denoisers (it removes the breaths and clicks the reference counts as speech).
- **False turns and phantom text** on noise without speech: no isolator changes them. Road, kitchen and fan
  noise start a turn in 7–20 % of clips with every VoxLock-family candidate, as today; a TV starts one in every
  clip and gets transcribed (it is the only voice there, so the isolator keeps it). Alkove starts fewer turns on
  noise (0–7 %) and transcribes less of the TV (301 words against 535).

## Krisp office and call centre: not run

#166's biggest VoxLock win was on Krisp's office and call-centre recordings. That set (1.16 GB) was deleted at
#170's finish. Downloading it again (1.16 GB) needs approval, which hadn't come by the end of this run, so only
Krisp's telephone set (133 MB) ran here. #170's AMI meeting cells are the open stand-in: real colleagues talking
10 or 20 dB under the user, through a room. There x7-longcall equals VoxLock (meet 10 dB: 25.8 against 25.8 %).

## Phone cost (Pixel 6a)

Tensor G1, the app's ONNX Runtime 1.28.0 for the VoxLock family, Alkove's own Rust engine for Focus; one
thread, screen awake, on the charger. "Beside a decode": Parakeet 110M's encoder decoding 8 s of audio in a loop
on two more threads, as #165 measured (a worst case: a real dictation decodes in bursts). "Unpinned" is how the
app runs in front (all eight cores); "cores 0-5" is the four little and two middle cores a background service
gets. CPU is thread CPU time over audio time: 100 % is one core, all the time. The raw runs are in the tables
file.

| model | chunk | alone, unpinned | beside a decode, unpinned | X1 core only | alone, cores 0-5 | beside a decode, cores 0-5 |
|---|---|---|---|---|---|---|
| VoxLock int8 (#165's) | 96 ms | 83 % | 140 % | 79 % | 133 % | 596 % |
| VoxLock int8 | 40 ms | 92 % | – | – | – | – |
| **x7-longcall int8** | 96 ms | **12 %** | **24 %** | 12 % | 25 % | 105 % |
| x7-longcall int8 | 48 ms | 17 % | – | – | – | – |
| x7-longcall q8-mlp | 96 ms | 17 % | 32 % | 16 % | 30 % | 128 % |
| x7-longcall q8-mlp | 48 ms | 20 % | – | – | – | – |
| x5 int8 | 96 ms | 23 % | 40 % | 22 % | 38 % | 51 % |
| x5 int8 | 40 ms | 27 % | – | – | – | – |
| **Alkove Focus + Cue** | 16 ms | **10 %** | **22 %** | 10 % | 20 % | 142 % |
| Alkove Focus + Cue, with a print | 16 ms | 10 % | – | – | – | – |
| Alkove Focus + Cue, little cores only | 16 ms | 155 % | – | – | – | – |

- **Both new models fit on one big core with room to spare**: x7-longcall int8 takes about a tenth of a core
  alone and a quarter beside a continuous decode; VoxLock takes 0.8 to 1.4 cores there. x7 is 6.7× cheaper than
  VoxLock alone (12 against 83 %) and 5.9× beside the decode, as the author's M4 figures predicted.
- **Alkove Focus costs about the same as x7** (10 % alone, 22 % beside the decode), not the several-times-cheaper
  figure its size suggests: it runs every 16 ms, and its timing includes Cue, which the SDK's chain needs. Sleep
  was off (it pauses both in long silences), so this is the cost while the user talks.
- **On the little and middle cores alone, beside a decode, both fall behind** (x7 105 %, Focus 142 %; VoxLock
  596 %): three busy threads on two middle cores. In front, the app gets every core, so this matters only for
  background capture (the bench service, a recognizer running behind another app).
- q8-mlp is slower than int8 on the G1 (17 against 12 %), the reverse of the author's M4 ranking at 80 ms.
- Enrolment (turning a 3 s voice sample into the model's voice input, once per lock): VoxLock 68–70 ms, x7 and
  x5 43–47 ms on a big core (94–144 ms on cores 0-5). Alkove's learner runs Timbre on 1.5 s windows instead;
  its author measures 2 ms per window on a 2026 phone (not timed here).

VoxLock alone ran at a real-time factor of 0.83 here against #165's 1.45, most likely because this run kept the
screen awake: an idle 6a slows its cores, and #165 doesn't record the screen state. So on one awake big core
VoxLock alone keeps up, but beside a decode it doesn't (1.42), and #165's verdict stands. The ratios between
models come from the same run.

## Method

`tools/asr-bench/asrbench/cleanup.py` with `asrbench/voxlock.py` and `asrbench/alkove_focus.py`, run by
`tools/asr-bench/run_186.sh`; the phone cost by `tools/cleanup-phone/` (`ort_hop_bench voxlock --hop 256`,
and `alkbench` for Focus). The asr-bench README has the commands.

- **The stream and the cells** are #166's, rebuilt from the same seed: each clip 0.5 s after the mic opens,
  noise, a room or a second talker over the whole stream, through the app's high-pass and SoftAgc (today's,
  #176's), then the candidate, then the app's offline loop and end-of-dictation gate. #166's own outputs were
  deleted at its finish, so today's pipeline, DF3 6 dB and VoxLock were rerun beside the new models, on the
  same streams. This run left out #166's 20 and 10 dB road, TV, kitchen and fan cells, where every candidate
  there was within a point, and added #170's AMI meetings (`meet-10`, `meet-20`: one participant's headset
  with the others' real speech through a room, 10 or 20 dB under) and Krisp's telephone recordings.
- **Candidates**, each after SoftAgc: today (`softagc`); DF3 at 6 dB; VoxLock live and with a sample (#165's);
  x7-longcall int8 live (`x7`), q8-mlp live (`x7q`) and int8 with a sample; x5 int8 live; Alkove Focus with
  no print (`alk-none`), learning a print live (`alk-learn`) and with a print from 8 s of the same speaker
  (`alk-print`); and VoxLock, x7, Alkove no-print and learn each followed by DF3 at 6 dB. A sample or print
  comes from another clip of the same speaker, clean, and is held in memory for the stream only.
- **Live locking** is VoxLock's rule for every VoxLock-family model: audio passes through until 3 s of
  speech has been heard, then that speech is the voice to keep. Alkove's learn mode is a port of its web
  SDK's rule: while Alkove's own speech detector hears speech, 1.5 s windows of Focus's output, at most one
  every 1.5 s; four that sound alike (about 6 s of the user) make a print, which Focus applies at the next
  pause.
- **Engines**: Parakeet Ultra (the shipped 4-bit encoder), Parakeet 110M and Whisper turbo, through the app's
  pipeline in the host harness on a Ryzen AI Max+ 395. Whisper turbo ran seven candidates on ten cells.
- **Ports checked**: the students' streaming loop gives output identical to the voxlock 1.3.0 package with the
  students' own hop-256 patch (max difference 0 on three to six streams per model); Alkove runs through its own SDK,
  built from source.
- **Scoring**: as #166: WER after the Whisper normaliser, Δ with a 95 % paired bootstrap interval; deletions
  and the first and last reference word; leaked background words (talker cells: the second talker's words in
  the transcript; meetings and Krisp: words of Finals inside stretches where only someone else speaks, per
  minute).

## Credits and licences

- VoxLock students by YamiSukkehirho (Hugging Face `YamiSukkehirho/voxlock-distill`, revision 5fe7d0f2,
  Apache-2.0), distilled from VoxLock 1.3.0 (Arbaz Siddiqui, Apache-2.0; REAL-TSE baseline by Ke Zhang,
  Apache-2.0). Their enrol graphs carry WeSpeaker's `voxceleb_ECAPA512`, fine-tuned (CC BY 4.0).
- alkove-focus-1-preview, alkove-timbre-1-preview and alkove-cue-1-preview by Eddy Bordi (Alkove), Apache-2.0;
  Focus started from GTCRN (Rong Xiaobin, MIT). Alkove's SDK and engine, Apache-2.0, built from source.
- DeepFilterNet3 (Schröter et al.), MIT / Apache-2.0, through the `deep-filter` 0.5.6 binary.
- Krisp Voice Isolation Benchmark (Krisp Technologies, CC BY-NC 4.0): evaluation only, kept local and
  deleted after the run, never committed, nothing tuned on it. VoxLock and its students were evaluated on it
  by their authors.
- LibriSpeech, AMI, FLEURS, SVQ (CC BY 4.0), FSD50K (CC0 / CC-BY), People's Speech (CC-BY 4.0), BUT ReverbDB /
  ADREAM / OK5 (CC-BY 4.0).
