<p align="center">
  <img src="fastlane/metadata/android/en-US/images/icon.png" alt="" width="96">
</p>

<h1 align="center">Marmalade STT</h1>

<p align="center">
  <b>Private, offline speech-to-text for your keyboard. Your voice stays on device.</b>
</p>

<p align="center">
  <img alt="version 1.3.1" src="https://img.shields.io/badge/version-1.3.1-F5A623">
  &nbsp;<img alt="license Apache-2.0" src="https://img.shields.io/badge/license-Apache--2.0-3DA639">
  &nbsp;<img alt="Android 9 or later" src="https://img.shields.io/badge/Android-9%2B-3DDC84">
</p>

<p align="center">
  <a href="https://f-droid.org/packages/app.marmalade.stt/"><img src="https://f-droid.org/badge/get-it-on.png" alt="Get it on F-Droid" height="80"></a>
</p>

<p align="center">
  <a href="#install">Install</a> ·
  <a href="#features">Features</a> ·
  <a href="#setup">Setup</a> ·
  <a href="#works-with-your-keyboard">Keyboards</a> ·
  <a href="#engines">Engines</a> ·
  <a href="#benchmarks">Benchmarks</a> ·
  <a href="#private-by-design">Privacy</a> ·
  <a href="BUILDING.md">Building</a> ·
  <a href="CHANGELOG.md">Changelog</a> ·
  <a href="#support">Support</a>
</p>

---

Marmalade STT turns your speech into text on your phone. Use it as the voice
input of your keyboard, and of apps that ask Android for speech input. Your
voice never leaves the device.

Turn on "Marmalade voice typing" and your keyboard's mic key opens a small
Marmalade panel that types what you say. It works with HeliBoard,
FlorisBoard, AnySoftKeyboard, Unexpected Keyboard, Android's own keyboard and
others ([the full list](#works-with-your-keyboard)). The setup guide
recommends a speech engine for your language and for your phone's memory and
speed. After that one download, it works without a connection.

<p align="center">
  <img src="fastlane/metadata/android/en-US/images/phoneScreenshots/01-keyboard.png" alt="The Marmalade panel typing a reply into a messaging app" width="200">
  &nbsp;<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/02-keyboards.png" alt="Setup guide: how each of your keyboards reaches Marmalade STT" width="200">
  &nbsp;<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/05-engines.png" alt="Setup guide: the engine recommended for this phone" width="200">
  &nbsp;<img src="fastlane/metadata/android/en-US/images/phoneScreenshots/07-private.png" alt="Welcome screen: private by design" width="200">
</p>

## Features

- **Private.** Speech is recognized on the phone. Audio is never saved or uploaded
- **Offline.** After a one-time download of a speech engine, it works without a connection
- **Live text.** Shows your words in real time as you speak, on most engines
- **Knows when you're done.** Smart Turn, the default for the speak-now popup, waits until you sound finished, so a pause to think rarely cuts you off
- **Multilingual.** 99 languages, with the best engine for yours picked automatically
- **Clean output.** Filler words removed, numbers as digits, your own replacements and verbal snippets
- **Audio files too.** Pick an audio file on the Dictate tab, or share one to the app, and its text lands in the Dictate box. It is read where it is and never copied
- **Free and open source.** No ads, no accounts, no analytics

## Install

Marmalade STT needs Android 9 or later.

- **[GitHub Releases](https://github.com/maxwhipw/marmalade-stt-android/releases)**:
  download the APK for your phone. Most phones need the `arm64-v8a` one;
  older 32-bit phones the `armeabi-v7a` one.
- **[F-Droid](https://f-droid.org/packages/app.marmalade.stt/)**: install
  it from the F-Droid app and it updates itself. F-Droid's builds are
  checked against ours, so they carry the same signature as the GitHub APKs.

Google Play Protect may block the APK as a "Harmful app" when you install
it. It isn't one: the app is open source, every release is built from this
repository with the same signing key, and audio never leaves your phone.
Tap "Install anyway" to install it.

Then open the app: the setup guide below walks you through the rest.

## Setup

On first launch a setup guide walks you through it; reopen it any time from
Settings → Setup guide. Every step but the speech model can be skipped.

1. **Microphone.** Allow it.
2. **Speech model.** First the languages you speak: the guide reads them
   from your phone (the app's language, the whole system language list and
   your keyboards' languages) and lists them. Change opens "Languages you
   speak", where you add languages or take them off without changing the
   phone's settings. That list can be changed later from the Engines tab or
   Settings. Then the engines for those languages together: the one
   recommended for your phone's memory and speed (see "Engines"), a lighter
   one when the recommended download is big (at most half its size, and less
   memory), and the others under "Other engines". Tap a card to pick it, then
   download it; it is selected when it finishes. For a phone that can't
   download, Import files is under the engines. The guide moves on once a
   model is installed, because the next steps try dictation. The download
   keeps going if the screen turns off or you leave the app.
3. **Voice keyboard.** Turn on "Marmalade voice typing" in Android's
   keyboard settings.
4. **Dictate from your keyboard.** The guide lists the keyboards you have
   turned on and says how each one's mic key gets to Marmalade (see "Works
   with your keyboard"). It warns when another voice keyboard, such as
   Google voice typing, is on, and has a box to try your mic key in.
5. **Speech recognition for other apps** (on phones that have this
   setting). Pick Marmalade STT as Android's speech recognition service;
   the guide opens the screen. Force-stopping the app makes Android switch
   back, so pick it again then.
6. **Try it** on the Dictate tab.

Settings → Appearance sets **Mode** (System, Light or Dark) and **Color**
(Marmalade, Midnight, Forest or Berry; Wallpaper on Android 12 and later);
the voice keyboard and the speak-now popup follow it.

## Private by design

No analytics, no tracking, no crash reporting, no accounts, and no server of
ours. Speech is recognized on the phone, and audio is never saved or
uploaded. The internet is used only to download the speech engines you
choose, from GitHub, and every file is checked against a
pinned SHA-256 hash. Android backup is turned off, so nothing is copied to
the cloud. Privacy policy: [PRIVACY.md](PRIVACY.md).

## When it stops

On the voice keyboard, in the speak-now popup and in other apps, Marmalade
uses Smart Turn v3 by default to detect when you have finished speaking. If
it cuts you off too early, switch to stopping at a pause, or set an end word
instead. On the keyboard a second tap always stops it, and it can also listen
until you tap. Settings → End of speech:

- **Voice keyboard**: **Auto-stop with Smart Turn** by default, **Tap to
  stop** to listen until you tap, or another auto-stop option. Smart
  Turn's end types your words and the keyboard stays open, so you can tap
  the mic and go on; the other auto-stop options close it, as ✓ does.
- **Other apps and the speak-now popup** (and Android's speech
  recognizer): **Auto-stop with Smart Turn** by default, or another
  auto-stop option.
- **Dictate screen**: stops only when you tap the mic, and adds your words
  at each pause.
  An audio file (the upload icon beside Copy, or a share from another app)
  is cut at the same pauses and transcribed into the same box, with the
  engine in use and your cleanup settings; one at a time, and not while you
  dictate. A long file keeps going with the screen off, with its progress
  and a Cancel button on the Dictate screen and in a notification. When it
  is done, **Save as file** saves the text in the box as a .txt file where
  you choose. A file that finishes while the Dictate screen isn't showing
  keeps its text until Dictate shows it, even if Android closed the app
  meanwhile.

The auto-stop options:

- **Auto-stop with Smart Turn**: after a short pause, a small bundled model
  (pipecat's smart-turn v3.2, 8.7 MB) judges whether you sounded finished,
  so a pause to think doesn't cut you off; after a longer silence it stops
  anyway. **Smart Turn patience** (Quick, Normal, Relaxed) sets how long it
  waits.
- **Auto-stop after a pause**: stops at the first pause of the **Pause
  length** you set (1.2 seconds by default), which also ends a sentence on
  the Dictate screen.
- **Say an end word** ("over" by default; list several separated by
  commas): stops when you say it on its own. "He fell over" doesn't count,
  and the word isn't typed.

On the voice keyboard and the speak-now popup, press and hold the mic in an
auto-stop mode to keep listening through every pause until you tap it.

## Clean text

Optional cleanup (Settings → Text cleanup) fixes capitals, and in English
removes filler words, turns "new line" and "period" into the real thing
(Voice commands, with Punctuation words under it) and writes numbers as
digits. Replacements for names the engine gets wrong, and snippets for text
you type often, work in any language whenever you speak into the mic (an app
that sends its own recorded audio gets the rest of the cleanup, not these).
Remove trailing period (off by default, any language) leaves the full stop off
the end of what you dictate, as in a chat message. On the voice keyboard and
the Dictate screen it comes back when you say more, so the sentences still
have theirs; in the speak-now popup and other apps each result loses its
stop, and two results in a row join without one. A transcribed audio file
keeps its stop, and so does a password or incognito field. The keyboard
forgets a held stop after an hour, or if Android closes the app while you're
on another keyboard. Phrases an engine "hears" in silence,
like "Thank you.", are removed when the mic heard only silence; a "Thank
you." you really say stays. Cohere Transcribe 2 Nano also cleans up as it
transcribes: its clean mode drops filled pauses such as "um", most "you
know"s and some false starts, in every language. With Remove filler words
turned off, English runs it word for word instead. The rules:
[textproc/README.md](textproc/README.md).

## Works with your keyboard

Turn on "Marmalade voice typing" and your keyboard's mic key opens a small
Marmalade panel that types what you say. Tested on an Android 15 emulator in
October 2026 with the versions shown, unless the table says otherwise:

| Keyboard | Its mic key | Works with Marmalade? | What to do |
|---|---|---|---|
| FUTO Keyboard 0.1.30 | Its Voice Input setting | Yes (also on a Pixel 8a) | See "Use with FUTO Keyboard" below |
| HeliBoard 4.1 | Opens the first voice keyboard that's on (toolbar mic) | Yes | Keep Marmalade the only voice keyboard that's on |
| Android's own keyboard (AOSP; LineageOS, GrapheneOS…) | Opens the first voice keyboard that's on | Yes | Keep Marmalade the only voice keyboard that's on |
| FlorisBoard 0.5.2 | Opens the first voice keyboard that's on | Yes | Keep Marmalade the only voice keyboard that's on |
| AnySoftKeyboard 1.13 | Opens the first voice keyboard that's on; with none on, Android's speech input | Yes, both ways | Keep Marmalade the only voice keyboard that's on |
| Unexpected Keyboard 2.1.0 | Asks which voice keyboard the first time, then remembers | Yes | Pick "Marmalade voice typing" |
| Fossify Keyboard 1.9.1 | Its "Voice typing method" setting | Yes, see below | Set it to Marmalade voice typing |
| OpenBoard 1.4.5 | Opens the first voice keyboard that's on | Yes, see below | Keep Marmalade the only voice keyboard that's on |
| Thumb-Key 5.1.17 | A swipe on the emoji key; switches to each voice keyboard that's on, so the last one usually wins | Yes, see below | Keep Marmalade the only voice keyboard that's on |
| Indic Keyboard | Opens the first voice keyboard that's on (from its source) | Not tested | Keep Marmalade the only voice keyboard that's on |
| SwiftKey | Microsoft's voice typing; with "Multi-modal voice typing" off (Rich input), Android's speech input | Maybe, not tested | Turn off Multi-modal voice typing |
| Gboard 14.2 (Google Play emulator image) | Its own voice typing, inside Gboard; its only voice setting removes the key | Mic key: no. Keyboard switcher: yes | Switch with Android's keyboard button, see below |
| Samsung Keyboard | Samsung voice input or Google voice typing, per Samsung's help page | Not tested | — |
| Hacker's Keyboard 1.41.1 | Only Google voice typing | Mic key: no. Keyboard switcher: yes | Switch with Android's keyboard button, see below |
| Simple Keyboard 6.7 | No mic key | Mic key: no. Keyboard switcher: yes | Switch with Android's keyboard button, see below |

**Keep Marmalade the only voice keyboard that's on.** Android lists
preinstalled voice keyboards first, so Google voice typing wins while it is
on. Turn it off in Android's keyboard settings (on most phones Settings →
System → Keyboard → On-screen keyboard); it stays installed.

**Gboard**'s mic key always starts Gboard's own voice typing, also with
Google voice typing turned off. Android's keyboard switcher still reaches
Marmalade: while Gboard is up, tap the keyboard button at the bottom right
of the navigation bar, pick "Marmalade voice typing", speak, and tap ✓ to
type the text and go back to Gboard. The switcher is Android's, not the
keyboard's, so it works the same from any keyboard whose mic key can't
reach Marmalade (tested with Gboard).

**Fossify Keyboard, OpenBoard and Thumb-Key** (on Android 14 and later)
don't ask Android to show them other keyboards, so Android shows them
Marmalade only after you've typed in Marmalade STT with them, and forgets it
at every restart. Type a letter in the setup guide's "Try it here" box with
that keyboard, once after each restart.

### Use with FUTO Keyboard

1. Turn on the Marmalade voice keyboard (setup step 3).
2. In FUTO Keyboard: Settings → Voice Input, turn on "Disable built-in
   voice input" ("Use voice input provided by external app"). FUTO versions
   that can be asked get a button for this in the setup guide instead;
   FUTO Keyboard 0.1.30 can't, so the guide shows these steps.
3. Tap FUTO's mic key. The Marmalade panel opens and listens straight away;
   the words in progress show underlined. Tap ✓ to type them, or the
   keyboard key to throw away the sentence in progress; either one (or
   Back) returns to FUTO. The mic button pauses and resumes listening, and
   holding it talks until you let go.

*(Checked with FUTO Keyboard 0.1.30 on a Pixel 8a and on the emulator.)*

### Other apps

- Apps with a "speak now" button that ask Android for speech input get a
  small Marmalade sheet, which returns what you say at the first end (Smart
  Turn by default). Tap the mic or Done to finish sooner.
- Apps that use Android's speech recognizer use Marmalade STT once you pick
  it as the speech recognition service (the setup guide's speech step opens
  the nearest Settings page): Settings → System → Language & region →
  Speech → Voice input on Android 17 (and Android 16 phones with Language &
  region), System → Languages → Voice input on 14 to 16, System →
  Languages & input → Voice input on 13, Apps → Default apps → Digital
  assistant app → Voice input on 12, and Apps & notifications → Advanced →
  Default apps → Assist & voice input (Assist app on 10, Digital assistant
  app on 11) → Voice input on 9 to 11. On 9 to 11 Voice input only shows once
  the assistant there is set to None.

## Engines

The setup guide recommends a speech engine for your language and for your
phone's memory and speed; you can download and try the others on the
Engines tab:

| Engine | Languages | Download | Live text |
|---|---|---|---|
| Parakeet Ultra (the default) | 25 European, detected | 402 MB | while you speak |
| Cohere Transcribe 2 Nano | Arabic, Chinese, Dutch, English, French, German, Greek, Italian, Japanese, Korean, Polish, Portuguese, Spanish, Vietnamese (held to the ones you speak) | 420 MB | while you speak |
| Parakeet 110M | English | 136 MB | while you speak |
| Parakeet Japanese | Japanese | 656 MB | while you speak |
| Canary 180M Flash | English, Spanish, German, French (it can't detect which) | 207 MB | while you speak |
| Canary 1B v2 | 25 European (it is told which, or chooses among those you speak) | 670 MB | while you speak |
| GigaAM v4 | Russian | 242 MB | while you speak |
| GigaAM Multilingual | Kazakh, Kyrgyz, Uzbek, Belarusian, Tajik, Azerbaijani, Armenian, Georgian, Russian (told yours) | 809 MB | while you speak |
| Nemotron 3.5 | Hindi, Arabic, Vietnamese (told yours) | 682 MB | streamed as you speak |
| X-ASR | Chinese (Simplified characters) | 168 MB | streamed as you speak |
| kulak | Turkish | 43 MB | while you speak |
| Omnilingual ASR | Tamil, Telugu, Kannada, Gujarati, Marathi, Malayalam, Nepali, Punjabi, Assamese, Sindhi, Amharic, Swahili, Georgian, Burmese, Khmer | 366 MB | while you speak |
| Qwen3-ASR | 30 (held to the ones you speak) | 987 MB | when you pause |
| Whisper Large v3 Turbo | 100 (held to the ones you speak) | 1.0 GB | when you pause |

With Recognition language on its default, the engines are held to the
languages you speak. With one, every engine that takes a language is told
yours. With several, Cohere Transcribe 2 Nano, Qwen3-ASR, Whisper and Canary
1B v2 choose among those only, phrase by phrase, while Nemotron 3.5 and
GigaAM Multilingual detect freely. "Detect automatically" lets every engine
that can listen for all its languages; Canary 1B v2 still chooses among
yours. Parakeet Ultra always works the language out itself
and can't be told.

The recommendation: Cohere Transcribe 2 Nano for its 14 languages on a phone
with 4 GB of memory or more (for Chinese only in Traditional characters),
X-ASR for Chinese in Simplified characters, GigaAM v4 for Russian, GigaAM
Multilingual for Kazakh, Kyrgyz, Uzbek, Belarusian, Tajik, Azerbaijani,
Armenian and Georgian, Parakeet Ultra for the other European languages,
Canary 1B v2 instead for Slovenian, Latvian, Danish, Romanian, Lithuanian,
Swedish, Finnish and Estonian on a phone with 4 GB of memory and a Pixel 6a's speed or
better (6 GB if somewhat slower), Nemotron 3.5 for Hindi, and Omnilingual
ASR for its 15 languages (for Georgian only on a phone with less than 4 GB),
and kulak for Turkish.
On a phone the Nano doesn't fit (3 GB or less, and 4 GB phones that report
under 3.37 GiB), the Nano's languages get what they got before it: Parakeet
Ultra (Canary 1B v2 for Greek and Dutch on those 4 GB phones with a Pixel
6a's speed or better), Parakeet Japanese for Japanese, and Nemotron 3.5 for
Arabic and Vietnamese. Korean and Chinese in Traditional characters keep the
Nano there, in a leaner mode that fits phones down to about 3 GB. Qwen3-ASR
is recommended for those two only on a phone where the Nano can't keep up,
and for Thai.
Whisper Large v3 Turbo is never recommended: it isn't made for phone
processors and is slow on most phones. For a language only it writes
(Hebrew, Catalan, Norwegian and 35 more), the setup guide and the Engines
tab show it as the only engine for that language, and you can still
download it. A phone short of
memory or speed gets Parakeet 110M for English, or Canary 180M Flash for
Spanish, German and French. A slower engine is recommended only where our
tests found it clearly more accurate ([Benchmarks](#benchmarks)).

Upstream models: Parakeet Ultra is Moondream's post-trained Parakeet TDT
0.6B v3, Parakeet 110M is NVIDIA's Parakeet TDT_CTC 110M and Parakeet
Japanese NVIDIA's Parakeet TDT_CTC 0.6B ja (it writes few commas; the app
ends each sentence with 「。」). Both Canarys need to be told the language:
unless you pick one, they use the first one you speak, and their cards say so
when that isn't one of theirs. If you speak several, Canary 1B v2 chooses
among those for each phrase. Canary 1B v2's vocabulary has no final sigma
(ς); the app restores it where the model marks the gap, which is about two
times in three.
X-ASR is X-ASR-zh-en by GilgameshWind, a small streaming engine for Chinese:
its full text lands about 1.5 seconds after you stop, however long you
spoke. It writes commas but rarely a full stop, numbers in Chinese
characters, and Simplified characters only.
kulak is ufak AI's ufakzeka-kulak, a small Turkish model: a fiftieth of
Whisper Large v3 Turbo's time to transcribe and a quarter of its memory,
a little less accurate. It writes capitals and punctuation, and numbers as
words.
Omnilingual ASR is Meta's Omnilingual ASR 300M CTC v2, a model for 1,600+
languages, offered for the 15 above. No other engine here writes Malayalam,
Nepali, Punjabi, Assamese, Sindhi, Amharic, Burmese or Khmer; for Georgian,
GigaAM Multilingual is more accurate but needs more memory. In Tamil, Telugu,
Kannada and Gujarati it makes a quarter to a half of
Whisper's character errors on FLEURS (about half on SVQ recordings, which
it wasn't trained on) and runs 5 to 23 times faster; in Marathi it makes about
half of Whisper's character errors, in Swahili about two thirds of its word
errors. It takes no
language setting and writes no punctuation, and numbers come out as words.
When it writes some words in a neighbouring script (Gujarati in Devanagari,
Telugu in Kannada), the app moves them into the script of your language.
Cohere Transcribe 2 Nano is Cohere and Cohere Labs' Cohere Transcribe 2.0
Nano (Apache-2.0), in our own ONNX export with 4- and 8-bit weights. It can detect
the language, but short phrases sometimes came out in another one, so it is
told the phone's language when that is one of its 14; with Recognition
language set to Detect automatically, or on a phone in another language, it
detects. It runs in its clean mode, which drops most filled pauses such as
"um", except in English with Remove filler words turned off.
GigaAM v4 and GigaAM Multilingual are Sber's GigaAM (salute-developers/GigaAM,
MIT), in our own int8 export; both write capitals and punctuation. GigaAM v4
transcribes Russian and English and is offered for Russian. GigaAM
Multilingual (v2) transcribes 21 languages and is offered for the nine above:
in eight of them it made 2 to 8 times fewer errors on FLEURS than the best
other engine we measured (for Kyrgyz the app had none), and Russian is there
for people who also speak one of those. Like the Nano, it is told the
phone's language when that is one of the nine (on its auto setting, short
Uzbek phrases sometimes came out in Cyrillic); otherwise it uses that auto
setting.

Each card shows how fast the engine is **on this phone** (a four-step
meter; the app measures the phone the first time, in about a second), its
quality from our tests (a five-step meter, measured in the language you
dictate in where we could, otherwise in English or the engine's own language
and marked so) and its languages. **Use**
picks an installed engine; **Show more** opens the details, the license and
the source. Engines too slow for the phone, and other engines you have
downloaded, are under **Other engines**. Where the Nano or X-ASR is the
recommended engine, it is the only card besides the engine in use, and every
other engine is under **Other engines**. *The speed figures come from runs
on a Pixel 8a or a Pixel 6a (each engine's source is in
[SpeedBudget.kt](app/src/main/java/app/marmalade/stt/install/SpeedBudget.kt)),
scaled to this phone.*

Settings → Speech → **Keep engine ready** (off by default) keeps the engine
in memory while the app is open, so listening starts faster, at the cost of
about 0.6 to 3 GB of memory. With it off, a phone with 6 GB of memory or
more keeps the engine for five minutes after you last used it, so the voice
keyboard opened again within that time listens at once; smaller phones free
it right away. Settings → Advanced (closed until you open it) → **Keep the
engine loaded after use** changes that time on any phone: Automatic (the
default, as above), Off, 30 seconds, 1 minute or 5 minutes. Android frees the
engine sooner whenever the phone runs short of memory.

An A/B benchmark to compare your engines on your own voice is under
Settings → Developer → Developer engines (off by default; see [BUILDING.md](BUILDING.md#developer-engines)).

## Benchmarks

How accurate and how fast each engine the app recommends is, measured with
the app's own engine files and audio pipeline. The error rates all come from
one run of every engine
([2026-12-full-rerun.md](docs/benchmarks/2026-12-full-rerun.md)), Qwen3-ASR's
from a repeat of its part with the app's own output limit
([2026-12-qwen3-uncapped.md](docs/benchmarks/2026-12-qwen3-uncapped.md)).
Lower is better in both columns.

| Engine | Recommended for | Error rate | Time to transcribe, vs Parakeet Ultra |
|---|---|---|---|
| Parakeet Ultra | European languages, except where an engine below is recommended | English 4.5 % WER¹; Spanish 2.5, German 4.6, French 4.9 % WER²⁵ | 1× |
| Cohere Transcribe 2 Nano | Its 14 languages, on phones with 4 GB or more (Chinese: Traditional characters only) | English 4.5 % WER¹; Spanish 2.2, German 3.9, French 3.9 % WER²; Greek 7.1, Arabic 5.0, Vietnamese 6.6 % WER, Japanese 3.8, Korean 4.6, Chinese 10.3 % CER (FLEURS, 100 clips; Japanese 200)¹⁰ | 1.0×⁸ |
| Parakeet 110M | English, on phones short of memory or speed | English 6.6 % WER¹ | 0.4× |
| Canary 180M Flash | Spanish, German and French, on phones short of memory or speed | English 5.8 % WER¹; Spanish 7.1, German 7.8, French 8.9 % WER² | 0.9×⁶ |
| Canary 1B v2 | 10 European languages: Slovenian, Latvian, Danish, Romanian, Lithuanian, Swedish, Finnish and Estonian on phones with 4 GB and a Pixel 6a's speed, Greek and Dutch only where the Nano doesn't fit (or for Dutch with Danish, Latvian or Slovenian) | Latvian 14.9 (Ultra 21.7), Slovenian 12.5 (22.0), Greek 16.8 (22.3), Danish 13.3 (17.9), Dutch 6.8 (8.1) % WER³; English 5.8 % WER¹ | 1.9×⁴ |
| GigaAM v4 | Russian | Russian 3.8 % WER (FLEURS, 100 clips; Parakeet Ultra 5.8)⁹ | 0.5×⁸ |
| GigaAM Multilingual | Kazakh, Kyrgyz, Uzbek, Belarusian, Tajik, Azerbaijani, Armenian, Georgian | Kazakh 5.4, Kyrgyz 6.1, Uzbek 5.1, Belarusian 4.4, Tajik 11.2, Azerbaijani 6.3 % WER (FLEURS, 100 clips each); Armenian 5.5 % WER, Georgian 1.7 % CER (50 clips)⁹ | 1.6×⁸ |
| Parakeet Japanese | Japanese, on phones the Nano doesn't fit | 5.4 % CER (FLEURS, 200 clips) | 1.0× |
| Omnilingual ASR | Tamil, Telugu, Kannada, Gujarati, Marathi, Malayalam, Nepali, Punjabi, Assamese, Sindhi, Amharic, Swahili, Burmese, Khmer; Georgian on phones with less than 4 GB | Tamil 10.7, Telugu 11.3, Kannada 6.1, Gujarati 6.9 % CER (FLEURS, 50 clips; Whisper Large v3 Turbo 19.6 to 26.8), 11.4 to 16.2 % on SVQ recordings (Whisper 21.1 to 31.9); Malayalam 9.1, Nepali 13.7, Burmese 15.0, Khmer 22.9, Marathi 13.4 % CER (Whisper 26.3), Swahili 23.9 % WER (Whisper 37.7) (FLEURS)¹¹ | 2.9×⁸ |
| X-ASR | Chinese (Simplified) | Chinese 11.2 % CER (FLEURS; 6.9 % on the sentences without numbers, which it writes in characters), 3.8 % (AISHELL-1) | 0.9×⁷ |
| kulak | Turkish | Turkish 10.1 % WER (FLEURS; Whisper Large v3 Turbo 7.2)¹² | 0.2×¹² |
| Qwen3-ASR | Thai; Korean and Chinese (Traditional) only where the Nano can't keep up | Thai 10.9 % CER (FLEURS, 50 clips; Whisper Large v3 Turbo 15.5); Chinese 9.0 % CER (FLEURS), 3.1 % (AISHELL-1); Korean 6.6 % CER (FLEURS), 6.1 % (Zeroth-Korean); English 6.2 % WER¹ | 5.2× |
| Nemotron 3.5 | Hindi; Arabic and Vietnamese on phones the Nano doesn't fit | Hindi 14.3, Arabic 10.6, Vietnamese 15.0 % WER (FLEURS, 100 clips each) | 2.8× |
| Whisper Large v3 Turbo | None: shown as the only engine for the languages only it writes | English 6.5 % WER¹; Spanish 2.0, German 4.1, French 6.2 % WER² | 10× |

¹ The mean of four public test sets: LibriSpeech test-clean and test-other
(read audiobooks), FLEURS and AMI (meetings), 200 clips each.

² FLEURS, 50 clips per language, so differences under about 3 points are
noise.

³ FLEURS, 100 clips per language; Ultra's in brackets. All 25 languages of both
are in [2026-12-full-rerun.md](docs/benchmarks/2026-12-full-rerun.md).

⁴ Measured against Parakeet Ultra on a Pixel 6a, not an 8a, then scaled by
the Pixel 6a speed-ups of the faster decoder and the 4-bit encoder in
[2026-10-canary-decoder-speed.md](docs/benchmarks/2026-10-canary-decoder-speed.md)
(it was 4.0×).

⁵ Parakeet Ultra's 4-bit encoder, which replaced its int8 one
([2026-10-4bit.md](docs/benchmarks/2026-10-4bit.md)).

⁶ The Pixel 8a's 1.9× scaled by the faster decoder's Pixel 6a speed-up
([2026-10-canary-decoder-speed.md](docs/benchmarks/2026-10-canary-decoder-speed.md)).

⁷ Measured on a Pixel 6a against Cohere Transcribe 2 Nano on six Chinese
clips, then scaled by the Nano's own ratio to Parakeet Ultra
([2026-12-chinese-candidates.md](docs/benchmarks/2026-12-chinese-candidates.md)).
It streams, so in use it transcribes as you speak.

⁸ Measured on a Pixel 6a against Parakeet Ultra's 4-bit encoder (1.18×,
0.48× and 1.65× its time for the Nano's 8-bit files, GigaAM v4 and GigaAM
Multilingual, 3.06× for Omnilingual ASR; the Nano's shipped 4/8-bit files
take 0.92× its 8-bit files' time), then scaled by that encoder's 0.94× of the int8 files' time, which is this
column's 1×
([SpeedBudget.kt](app/src/main/java/app/marmalade/stt/install/SpeedBudget.kt);
runs in [2026-12-cohere-transcribe-2.md](docs/benchmarks/2026-12-cohere-transcribe-2.md),
[2026-12-gigaam.md](docs/benchmarks/2026-12-gigaam.md) and
[2026-11-omnilingual-engine.md](docs/benchmarks/2026-11-omnilingual-engine.md)).

⁹ FLEURS's training split may be in GigaAM's training data, which would
flatter these numbers. On VoxPopuli recordings in Polish and Romanian that
effect was 2 to 5 points, far below GigaAM Multilingual's lead in its eight
languages; in Russian, Sber's own tests on other sets agree in direction
(average WER 5.99 for GigaAM v4 against Parakeet Ultra's 12.84)
([2026-12-gigaam.md](docs/benchmarks/2026-12-gigaam.md)).

¹⁰ The shipped files, with a mixed 4- and 8-bit encoder: on all 16 test sets
within noise of the 8-bit files they replaced
([2026-12-nano-quant.md](docs/benchmarks/2026-12-nano-quant.md)).

¹¹ Omnilingual ASR was trained on FLEURS's training split, which flatters its
FLEURS numbers; SVQ wasn't in its training, and there it still makes about
half of Whisper's errors
([2026-11-omnilingual-engine.md](docs/benchmarks/2026-11-omnilingual-engine.md)).

¹² FLEURS, Turkish, 400 clips. Speed: measured on a Pixel 6a against Whisper Large v3 Turbo on 14
Turkish clips (0.02× its time), then scaled by Turbo's ratio to Parakeet
Ultra ([2026-12-turkish-small.md](docs/benchmarks/2026-12-turkish-small.md)).

WER is the share of words the engine got wrong; CER counts characters, for
Japanese, Chinese, Korean, Thai, Georgian and the scripts of Omnilingual ASR's languages. Accuracy was measured on a desktop
computer running the app's engine files. Speed is the time to transcribe the
same 11 LibriSpeech clips on a mid-range 2024 phone (Pixel 8a, 4 threads), relative
to Parakeet Ultra, which needs about 0.75 seconds for 10 seconds of speech
there (Parakeet Japanese was timed in a separate run of the same kind, with
two Japanese clips added). A faster phone speeds up every engine by about
the same factor. Method and full results: [docs/benchmarks/](docs/benchmarks/), mainly
[2026-12-full-rerun.md](docs/benchmarks/2026-12-full-rerun.md) (every error rate
above), and on how the engines were chosen
[2026-09-host-wer.md](docs/benchmarks/2026-09-host-wer.md) (English, Spanish,
German, French), [2026-10-japanese.md](docs/benchmarks/2026-10-japanese.md),
[2026-10-nemotron-decision.md](docs/benchmarks/2026-10-nemotron-decision.md)
(Chinese, Korean, Hindi, Arabic, Vietnamese),
[2026-12-cohere-transcribe-2.md](docs/benchmarks/2026-12-cohere-transcribe-2.md)
(Cohere Transcribe 2 Nano; its shipped files in
[2026-12-nano-quant.md](docs/benchmarks/2026-12-nano-quant.md)),
[2026-12-gigaam.md](docs/benchmarks/2026-12-gigaam.md) (GigaAM),
[2026-11-omnilingual-engine.md](docs/benchmarks/2026-11-omnilingual-engine.md)
(Omnilingual ASR),
[2026-12-turkish-small.md](docs/benchmarks/2026-12-turkish-small.md) (kulak) and
[2026-10-pixel8a-mem.md](docs/benchmarks/2026-10-pixel8a-mem.md) (speed).

## Languages

Fast engines cover English, Bulgarian, Croatian, Czech, Danish, Dutch,
Estonian, Finnish, French, German, Greek, Hungarian, Italian, Latvian,
Lithuanian, Maltese, Polish, Portuguese, Romanian, Russian, Slovak,
Slovenian, Spanish, Swedish, Ukrainian, Japanese, Hindi, Arabic and
Vietnamese, and through GigaAM Multilingual Kazakh, Kyrgyz, Uzbek,
Belarusian, Tajik, Azerbaijani, Armenian and Georgian. Turkish gets kulak, a
small fast engine. Chinese gets X-ASR, a
light streaming engine that writes Simplified characters; Traditional
Chinese and Korean get Cohere Transcribe 2 Nano, in a leaner mode on phones
with less than 4 GB of memory. Omnilingual ASR covers Tamil, Telugu,
Kannada, Gujarati, Marathi, Malayalam, Nepali, Punjabi, Assamese, Sindhi,
Amharic, Swahili, Burmese and Khmer, faster than Whisper. Thai gets
Qwen3-ASR, which you can also pick for any of its 30 languages, English included. Other languages
work through Whisper Large v3 Turbo, which is slow on most phones: the app
shows it as the only engine for them and doesn't recommend it.
Settings → **Recognition language** is the language you speak: the phone's
language (the default), Detect automatically, or one you pick. It decides
the recommended engine and is passed to the engines that take a hint.

The app itself is in 21 languages: English, Arabic, Chinese (Simplified and
Traditional), Czech, Dutch, French, German, Hindi, Indonesian, Italian,
Japanese, Korean, Polish, Portuguese (Brazil), Russian, Spanish, Swedish,
Turkish, Ukrainian and Vietnamese. It follows the phone's language (Android
13 and later: Settings → Apps → Marmalade STT → Language). The privacy policy
(with a translated summary), the licenses screen and the English-only cleanup
words stay English. Translation rules: [docs/i18n/](docs/i18n/).

## Open source

Marmalade STT is Apache-2.0 licensed (releases up to 1.2.3 were MIT). Every
component's and speech engine's license is in [NOTICE.md](NOTICE.md) and
under Settings → About → Open-source licenses. The licence covers the
project's own files; third-party files keep their own licences. Apache-2.0
grants no rights to the project's name or logo (section 6). To build it
yourself, see [BUILDING.md](BUILDING.md); design decisions are in
[docs/ARCHITECTURE.md](docs/ARCHITECTURE.md), and every change in
[CHANGELOG.md](CHANGELOG.md).

## Support

If you'd like to support it, Settings → Support links to
[GitHub Sponsors](https://github.com/sponsors/maxwhipw); the app is the same
either way. Donations are voluntary and not tax-deductible. Found a bug?
Settings → Support → Report a bug, or
[open an issue](https://github.com/maxwhipw/marmalade-stt-android/issues).

## Thanks

People who went above and beyond to help find and fix bugs:

- [@theScrabi](https://github.com/theScrabi): reported the speech recognizer
  problem fixed in 1.2.1 and built a tester app for Android's recognition
  service.
