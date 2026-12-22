# Changelog

All notable changes to **marmalade-stt-android** will be documented here.
The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project follows [Semantic Versioning](https://semver.org/).

## [Unreleased]

## [1.3.1] - 2026-12-22

### Changed
- Speech engines now keep to the languages you speak. If you speak one, every
  engine that can be told a language is told yours. If you speak several,
  Cohere Transcribe 2 Nano, Qwen3-ASR and Whisper Large v3 Turbo choose among
  those only, for each phrase anew. A short or quiet phrase used to come out
  in some other language now and then. With "Detect automatically" they still
  listen for every language (#247).
- Qwen3-ASR makes fewer mistakes when it is told your language, most of all
  in Cantonese (#247).
- Deleting a snippet or a word rule now offers Undo for a few seconds, which
  puts it back in its old place (#314).
- Every accuracy bar now comes from one round of tests of all the engines, on
  the files the app downloads and with today's speech pipeline; they used to mix
  runs from different months. Most bars that move go up by one, as the test
  no longer skips words that the reference texts put in brackets: Parakeet
  Ultra in German, French, Polish and Portuguese, for example. Whisper Large
  v3 Turbo and Qwen3-ASR also get bars in Cantonese, Thai, Indonesian,
  Filipino, Persian, Malay and Macedonian.
- Thai now gets Qwen3-ASR as its recommended engine: it makes fewer mistakes
  there than Whisper Large v3 Turbo, which the app doesn't recommend. On phones
  with less than about 5 GB of memory it is marked as maybe not fitting.
- With Chinese or Korean and one of Indonesian, Filipino, Persian, Malay or
  Macedonian chosen together, the app now recommends the best engine for the
  Chinese or Korean instead of Qwen3-ASR, which makes far more mistakes in
  those five. Whisper Large v3 Turbo is offered beside it for the other
  language.
- For Dutch with Danish, Latvian or Slovenian, the app now recommends Canary 1B
  v2, which writes both, instead of Cohere Transcribe 2 Nano, which writes none
  of those three (#316).

### Fixed
- When the screen goes off while the voice keyboard is open, your other keyboard
  comes back. Before, the voice keyboard could start listening by itself once
  the screen was back on (#325).
- When the screen goes off right after turning the phone, the Dictate screen's
  microphone now turns off with it. Before, it could stay on a second or two
  longer. The text so far is kept, as before (#326).
- On Android 16, turning the phone or the theme changing while the voice
  keyboard is open no longer closes it. In apps that rebuild their screen this
  mostly ended the dictation and brought your other keyboard back (#324).
- The voice keyboard no longer opens a little too low now and then, with its
  last line under the navigation bar. Seen on Android 15, with
  the phone's animations turned off (#322).
- If you speak several languages, Write numbers as digits no longer changes
  words of the others: Polish, Czech and Slovak "ten" became 10, Swedish
  "eleven" 11, and with Turkish first, English "on the table" became "10 the
  table". Such a word is now a number only where that is clear ("ten dollars",
  "ten thirty"). Punctuation words follow the same rule: with Spanish or French
  beside English, "colon" stays a word (also "period" with Swedish). With one
  language nothing changes (#320).
- If you speak English and another language, Remove filler words no longer
  deletes words of the other one: German "er" and "um", Danish and Dutch "er",
  Portuguese "um", French "ah". Those stay in your English too; "uh", "hmm" and
  the rest still go. With English alone nothing changes (#319).
- With Danish, Latvian or Slovenian and a second language, Canary 1B v2 no
  longer translates the second one into the first. If you speak several
  languages, it now listens for each of them, and only for them, also with
  "Detect automatically" (#316).
- In setup, Cancel (or Retry) stays in view when a download is blocked or
  stalls; the message used to push it off the screen (#253).
- "Scratch that" removes only what you dictated. Before, with no sentence end
  before it, it could remove all the text before the cursor, including a whole
  message you had typed. It still removes the last sentence, or back to the last
  line break, also after you stop and tap the mic again. Once you edit the text
  yourself, it leaves what came before alone (#164).
- Text you select before dictating with the voice keyboard is now replaced
  only once there are words to replace it with. Before, the live text took its
  place at once, so cancelling, leaving the app or a cough that turned out to
  be no words deleted the selected text. While text is selected, the live text
  shows in the keyboard only (#282).
- A very long run of digits after a $ or € sign no longer makes the text
  cleanup fail, which lost the dictation or, in the speak-now popup and in apps
  that use the phone's speech service, closed the app's process (#299).
- With the phone's storage full, storing the recommended engine no longer
  crashes the app, which could happen at every start (#302).
- The licences screen and NOTICE.md now credit Hugging Face Transformers (IBM
  and The HuggingFace Team) and torchaudio for the Granite Speech engine's
  audio features, ported from their code (#297).
- The licences screen and NOTICE.md now name every change made to sherpa-onnx:
  ten Kotlin files are included, two of them modified, and five changes to its
  native code were missing from the screen (#303).
- Closing the voice keyboard or the speak-now popup while the speech engine is
  still loading now turns the microphone off at once. Before, it stayed on,
  with nothing kept, until the engine had loaded: several seconds on slower
  phones (#283).
- If the microphone fails for good while you dictate (a headset that keeps
  dropping out, for example), what you said until then is now written before
  the error shows. Before, everything not yet written was lost, which with Tap
  to stop was the whole dictation (#284).
- Rotating the phone, or the dark theme switching on, no longer turns the
  microphone back on while the voice keyboard is paused. The delete key
  right after such a change no longer deletes text that was selected when you
  first tapped the field (#290).
- Rotating the phone while you dictate with the voice keyboard no longer loses
  the words not yet written, in apps that rebuild their screen: listening goes
  on, and the text lands in the same field (#306).
- What you say in the speak-now popup now reaches home-screen widgets, and other
  apps with nothing open on the screen, on Android 14 and later. Android used to
  stop them from opening with the result, and the words were lost (#289).
- End words you typed in Settings are now saved when you switch to another tab,
  rotate the phone or leave the app, not only after Done (#291).
- "At three fifty degrees" is now written "at 350 degrees", not "at 3:50
  degrees": a unit, currency or percent after the numbers makes them an amount,
  not a time (#287).
- "A hundred and fifty dollars" is now written "$150", not "a hundred and $50".
  "A hundred" and "a thousand and one nights" stay as words (#286).
- In Chinese, Japanese, Thai and other languages written without spaces, what
  you say after tapping Send in the middle of a sentence is no longer lost
  (#288).
- End words can be separated with the Chinese, Japanese or Arabic comma too.
  Before, they were saved as one end word that never matched. If yours were,
  edit the field once to save them again (#292).
- Cancelling an audio file that is still being opened, for example one a cloud
  storage app is downloading, now stops at once. Before, the transcription went
  on waiting for the file, and you couldn't dictate on the Dictate screen
  meanwhile (#285).
- Removing the engine you use now switches to another engine on your phone if
  there is one. Before, the app could switch to one that wasn't downloaded and
  say that no speech model was installed (#293).
- On phones set only to Hebrew, Persian, Urdu or another right-to-left
  language the app isn't translated into, the English screens now run left to
  right, with full stops at the end of sentences (#294).
- Apps that ask for Mandarin under the code "cmn" (cmn-Hans-CN, cmn-Hant-TW)
  now get your Chinese engine instead of a "language not supported" error
  (#296).
- An "um" that the speech engine writes as its own sentence no longer leaves a
  double full stop behind ("I went there.. And then", #299).
- A comma before a name that starts with a dot is kept: "C#, .NET and Java" no
  longer becomes "C#.NET and Java" (#299).
- Saying "yes, yes, yes" in Korean or Hindi ("네 네 네", "जी जी जी") no longer makes
  the live text disappear, or loses the word when it is said many times over.
  Hindi words that differ only in a vowel sign no longer count as the same word
  (#299).
- "There was no one in the morning" no longer becomes "There was no 1 in the
  morning". "At one in the morning" still becomes "at 1 in the morning" (#299).
- Ranges said without "to" stay words: "five ten minutes" no longer becomes "510
  minutes", nor "ten fifteen minutes" "10:15 minutes". So do "fifty fifty" and
  "twenty four seven" (#299).
- "One hundredth of a second" stays as you said it; it became "100th of a second"
  (#299).
- Turkish "yirmi beşer lira" (25 lira each) stays as said; it became "20 beşer
  lira" (#299).
- Turkish and Azerbaijani snippet triggers and dictionary words with an i or ı
  now match when the engine writes them with a capital: "imzam" matches
  "İmzam", and "ışık" "Işık" (#299).
- End words of more than one word now work in Hindi, Bengali, Tamil and other
  scripts with vowel signs ("हो गया"), and an end word is recognised after a
  sentence that ends in "।", "؟" or "۔". A word that differs from yours only in
  a vowel sign no longer ends dictation (#298).
- Another app can no longer crash the voice keyboard by sending Marmalade STT
  data only that app can read. The speak-now popup now returns your words to
  such an app too; on Android 12 and older they were lost (#300).
- Apps that ask which languages Marmalade STT understands now get your phone's
  language, also when you set the app itself to another one in Android's
  settings or chose a regional preference such as Celsius. Before, such an app
  could decide that your language isn't supported (#300).
- If the app's settings can't be read, the voice keyboard now cleans up text with
  the standard settings. Before, it crashed each time it opened (#302).
- Cancelling an engine export while a slow storage app is still creating a file
  or the folder no longer leaves it behind empty: it is deleted once the storage
  app has made it (#302).
- A download notification no longer stays behind when Android's daily time limit
  for downloads pauses one, or when two downloads end at the same moment they
  start (#302).
- A phone that loses power right after an engine downloads or updates no longer
  risks a damaged engine that has to be downloaded again (#302).
- Cancelling an audio file, or an app cancelling its request, just as it starts no
  longer keeps the speech engine in memory with nothing to free it (#298).
- The voice keyboard no longer opens late while another engine is being updated or
  removed, or the engine used before is being unloaded (#298).
- Qwen3-ASR's text no longer comes late when the engine ends it with a different
  end mark than usual: it then went on writing made-up text, which the app threw
  away, until its length limit (#307).
- A damaged speech engine file no longer crashes the app: it now says the speech
  model couldn't be loaded (#310). A streaming engine that fails while you
  dictate now ends that dictation with an error instead of crashing (#313).
- Cancelling an audio file now ends it at once also when the app the file comes
  from has stopped answering, such as cloud storage that lost its connection.
  Before, dictation stayed blocked until that app answered (#309).
- "Twenty thirty second clips" stays in words. Before, it became "20 30 second
  clips" (#311).
- A digit said three times or more, as in a phone number, now shows in full in
  the live text in most languages, not only in English: "cinco cinco cinco" used to
  show one "cinco" until you paused (#311).
- When you set the app itself to another language in Android's settings, that
  language no longer counts as one of the phone's own languages as well (#312).
- Transcribe no longer closes the app on a phone without a file picker: it says
  there is none, and so do Import and Export (#301).
- Closing Android's first microphone question without answering no longer sends
  you to the phone's settings: the app asks again (#301).
- In setup, TalkBack no longer announces a download as finished when you only
  picked another engine, and it announces one that finishes while another engine
  is picked (#301).
- In setup, TalkBack and Voice Access now say which engine each Download,
  Cancel, Resume and Retry button is for (#301).
- The snippet, dictionary and import dialogs now scroll when they don't fit, as
  on a phone held sideways or with large text (#301).
- Sharing an audio file while you choose your languages during first setup no
  longer jumps past the rest of the setup (#301).
- The languages you can add are now in alphabetical order on phones in a
  language the app isn't translated into (#301).
- Links now show their address when the phone has no browser to open them.
  Before, nothing happened (#301).
- The languages page now says when a change couldn't be saved (#301).
- TalkBack now reads the name of the Add button for snippets and dictionary
  rules, which had none (#301).
- On phones set to a language the app isn't translated into, such as Persian,
  numbers and sizes on the English screens now use Western digits and English
  units (#308).

## [1.3.0] - 2026-12-21

### Added
- A Bluetooth headset's mic on the voice keyboard (#246, GitHub #41): while
  a classic hands-free headset is connected (music-only headphones and
  speakers don't count, and LE Audio headsets use the phone's mic), a Bluetooth
  key shows beside the keyboard key. A tap switches between the phone's mic,
  still the default, and the headset's, at once while listening too, and the
  choice is remembered (one for every headset). The lit key, with a dot
  either side, shows the headset's mic is in use. Only while you dictate:
  the headset is given back when listening ends. If the headset goes away,
  is refused or drops its link mid-dictation, listening carries on with the
  phone's mic and the talk line says "Switched to the phone mic". Android 12
  and later; no new permission.
- "Keep the engine loaded after use" in a new Settings → Advanced section,
  closed until you open it (#262, GitHub #40): how long the speech engine
  stays in memory after voice input stops, so the next start skips loading
  it. Automatic (the default) is as before: 5 minutes on phones with 6 GB of
  memory or more, none on smaller ones. Off, 30 seconds, 1 minute and
  5 minutes apply on any phone. A new choice applies to an engine already
  waiting, and Android still frees it at once when memory runs low.
- Save as file after an audio file (#222): when a file finishes, the card
  that showed its progress on the Dictate screen says it's done and offers
  **Save as file**, which saves the text in the box as a plain .txt file
  where you choose in Android's file picker, named after the audio file.
  Its ✕, Clear, or a new file or dictation hides the card. While the
  picker is open, the text in the box waits in the app's private storage
  (#254), so Android closing the app behind the picker no longer loses it:
  the text is back when the app returns, and the save goes through. It is
  deleted as soon as the picker returns, saved or cancelled. PRIVACY.md
  says so.
- A file that finishes while the Dictate screen isn't in front keeps its
  text until Dictate shows it (#222): before, swiping the app from Recents
  first lost the text. The text as recognized (before your cleanup and
  replacement settings, which apply when it's shown) and the file's name
  wait in the app's private storage, also for a file that stopped early or
  was cancelled from the notification, or when you leave Dictate within a
  moment of it showing the text. They are deleted once the Dictate screen
  has shown them for a moment, or sooner if you clear the text or close
  its card, start another file, or they can't be read back. The done notification now
  opens the Dictate tab. Audio is never saved. PRIVACY.md says so.
- "Remove trailing period" in Settings → Text cleanup (#249, GitHub #34), off
  by default: the full stop at the end of what you dictate is left off, as in
  a chat message. Only the last one: on the voice keyboard and the Dictate
  screen it goes back before the next sentence when you say more. On the
  keyboard that works in a later session too, while the text before the
  cursor is as it was left (spaces you typed after it are fine, a line break
  isn't), for up to an hour, and unless Android closed the app while you were
  on another keyboard; nothing comes off when text follows the cursor in its
  paragraph, or in a password or incognito field, which keeps its stops as
  with the switch off. The speak-now popup
  and other apps get each result without its final stop (two in a row join
  without one). A transcribed audio file keeps its stop. Each script's full
  stop counts (. 。 । ။ ። ۔ ។ ։ ．). Question and exclamation marks,
  ellipses, abbreviations ("etc.", "U.S.", "Dr."), and a "period" you say
  aloud stay.
- A delete key on the voice keyboard, between the mic and Done (#168,
  #228, GitHub #25). One tap deletes the word before the cursor and the
  space before it; hold it to keep deleting, the first word after half a
  second (or your phone's touch & hold delay, if that is longer) and then
  three words a second. Punctuation goes with its word, a line break takes
  a tap of its own, and Chinese, Japanese and Thai go one word at a time.
  With text selected, it deletes the selection. In a password field, and
  in a terminal or another field whose text a keyboard can't read, it
  deletes one character a tap. While you are speaking (the words still
  underlined) it is greyed out.
- Choose the languages and the engine in the setup guide (#244, GitHub #31
  and #42). The speech model step shows the languages you speak, read from
  your phone (the app's language, every system language and your keyboards'
  languages): a phone in Greek and English gets an engine that does both
  well. Change opens "Languages you speak", where you add languages or take
  them off without touching the phone's settings; that choice stays,
  through a later setup too. The Engines tab and Settings open it later
  too. Settings →
  Recognition language's default now means those languages. A phone set to
  Chinese (Hong Kong or Macau) starts on Cantonese, with Chinese ready to
  tick on "Languages you speak". Below
  the languages, the engine recommended for them and your phone, a lighter
  one when that download is big (at most half its size), and the others
  under "Other engines". Tap a card to pick it before downloading. Setup
  still needs one engine installed before it moves on.
  The engine badge in setup and on the Engines tab now says "Recommended
  for you", since it is for your languages as well as your phone.
  Download starts at once, in setup and on the Engines tab: the button
  already says the size (an update still asks). Setup moves on by itself
  when the download finishes.
  The setup steps after the model are shorter. The voice keyboard step keeps
  its status and button, with one note about Android's standard keyboard
  warning. Each keyboard's card on "Dictate from your keyboard" is two or
  three numbered steps in that keyboard's own labels, with a button to its
  settings where the steps need them (FUTO Keyboard, Fossify, SwiftKey).
  "Set as system speech recognition" shows its numbered steps right under
  the title. Import files sits under the engines.
- Push to talk on the voice keyboard (#132, GitHub #12): press and hold the
  mic key to talk, and let go to stop; the text lands and the keyboard stays
  open for the next take. A tap works as before, by your End of speech
  setting. A hold counts after half a second, or after your phone's touch &
  hold delay if that is longer. With TalkBack or Switch Access, the mic's
  "Lock listening" action keeps listening until you tap again. This replaces
  holding the mic to lock listening on the keyboard; the speak-now popup
  still locks.
- Model import and export, in every build, Google Play's too (#211, #232,
  GitHub #8 and #11). In an engine's details, Import files or Import a folder
  installs the engine from its files, for example ones downloaded on a
  computer or exported from another phone; Export files copies an
  installed engine's files, under their download names, into a new folder
  with a SHA256SUMS list; Copy download links puts the files' addresses on
  the clipboard. The setup guide offers Import and Copy download links
  under the engine picked there. Every imported file must match one of the
  engine's files by size and SHA-256 before anything is installed; other
  files are refused, each with its reason, and no archive is ever opened.
  A partial import waits like a paused download, and the download fetches
  only what is still missing. No storage permission is needed.
- Transcribe an audio file (#137, GitHub #14 and #28): the new audio-file icon
  beside Copy on the Dictate screen opens Android's file picker, and an
  audio file shared to Marmalade STT from another app does the same. The
  text lands in the Dictate box as dictated text would, through the engine
  in use and your cleanup settings. The file is decoded by Android itself,
  read where it is (no copy is made) and never leaves the phone. A long
  file keeps going with the screen off or the app in the background, with
  its progress and Cancel on the Dictate screen and in a notification. One
  at a time, and not while you dictate. The app now asks Android for
  three more permissions for this: a "media processing" foreground service
  (Android 15+) and a wake lock, held only while a file is transcribed, and
  on Android 13+ the notification permission, asked for once, when the
  first file is transcribed (#232; never for model downloads). Without it
  the file is still transcribed, with its progress and Cancel on the
  Dictate screen. When a file ends with the app out of sight, a
  notification says whether it was transcribed or stopped early; the app
  then says why.
- kulak, ufak AI's small speech model for Turkish (#259), now the recommended
  engine for Turkish on every phone, in place of Whisper Large v3 Turbo,
  which is still offered under Other engines. On a Pixel 6a it transcribes in a fiftieth of Turbo's time, and the
  text lands under 2 seconds after you stop instead of 10 to 36. On FLEURS
  Turkish it gets 10.1 % of words wrong against Turbo's 7.2 %. A 43 MB
  download that needs about 400 MB of memory. It writes capitals and
  punctuation, and numbers as words. If you already use an engine, nothing
  changes until you pick the new one.
- X-ASR, a streaming speech model for Chinese (#234), now the recommended
  engine for Chinese written in Simplified characters, in place of Cohere
  Transcribe 2 Nano. Text appears as you speak, and the full text lands
  about 1.5 seconds after you stop, however long you spoke (Qwen3-ASR took
  4 to 28 seconds on a Pixel 6a). On our tests it is as accurate as
  Qwen3-ASR in FLEURS sentences without numbers (6.9 % of characters wrong,
  against 6.6 % and the Nano's 8.3 %), and a little behind it on AISHELL-1
  (3.8 % against 3.1 %). A 168 MB download that needs about 250 MB of
  memory. It writes commas but rarely a full stop, and numbers in Chinese
  characters (二零一一年, not 2011). It writes Simplified characters only,
  so phones set to Traditional Chinese (Taiwan, Hong Kong, Macau) keep
  their current recommendation. Qwen3-ASR stays available in its 30
  languages. If you already use an engine, nothing changes until you pick
  the new one.
- GigaAM v4 and GigaAM Multilingual, Sber's speech models (#208, GitHub
  #24). GigaAM Multilingual is now the recommended engine for Kazakh,
  Kyrgyz, Uzbek, Belarusian, Tajik, Azerbaijani, Armenian and Georgian: on
  our FLEURS tests it gets 4 to 11 % of words wrong (Georgian: 1.7 % of
  characters), against 24 to 112 % for Whisper Large v3 Turbo and 23 to
  41 % for Omnilingual ASR. Kyrgyz had no engine before. GigaAM v4 is now
  the recommended engine for Russian: 3.8 % of words wrong against Parakeet
  Ultra's 6.4 %, in half its time. GigaAM Multilingual listens for your
  phone's language when it is one of those nine languages or Russian, or
  for the one you choose in Settings → Recognition language: left to detect
  the language, it wrote short Uzbek phrases in Cyrillic (29 of 697 short
  phrases, against none with Uzbek set). Downloads of 242 MB (v4) and
  809 MB (Multilingual), with live text. If you already use an engine,
  nothing changes until you pick the new one.
- Cohere Transcribe 2 Nano, Cohere's speech model for 14 languages (#202):
  English, French, German, Italian, Spanish, Portuguese, Greek, Dutch,
  Polish, Chinese, Japanese, Korean, Vietnamese and Arabic. It listens for
  your phone's language, or the one you choose in Settings → Recognition
  language (#205): left to detect the language, it wrote short phrases in
  another language far more often (Polish: 7 to 38 of 116 short phrases,
  against 0 or 1 with Polish set). On phones with 4 GB of memory or
  more it is now the setup guide's one recommendation for those languages,
  and the Engines tab shows it with the engine in use; the other engines
  move under Other engines and still work. On our tests it makes clearly
  fewer mistakes than the previous pick in French, Dutch, Greek, Arabic,
  Japanese, Korean and Vietnamese (Greek: 9 % of words wrong against 28 %),
  about as many in English, Spanish, German, Italian, Portuguese and Polish,
  and more in Chinese than Qwen3-ASR. A 420 MB download, with live text: its
  encoder is mostly 4-bit, its most sensitive layers 8-bit, which on our tests
  is as accurate as all-8-bit files 150 MB larger and needs less memory, so it
  fits 4 GB phones (#240). If you already use an engine, nothing changes until
  you pick the new one.
  It writes clean text (#209): in English it leaves out "um"s and "uh"s,
  most "you know"s and "I mean"s and some false starts. Turn off Settings →
  Text cleanup → Remove filler words to keep them. On read speech in ten
  of its languages it dropped no real words.
- Omnilingual ASR, Meta's speech model for 1,600+ languages (#184), as the
  engine for Malayalam, Nepali, Punjabi, Assamese, Sindhi, Amharic,
  Georgian, Burmese and Khmer, which no engine covered before, and the
  recommended engine for Tamil, Telugu, Kannada and Gujarati: on our tests
  it makes a quarter to a half of Whisper Large v3 Turbo's character
  errors there on FLEURS (about half on SVQ, which it wasn't trained on),
  runs 5 to 23 times faster on a Pixel 6a and fits phones with less
  memory. A 366 MB download, with live text. It writes no punctuation and
  spells numbers out. When it writes words in a neighbouring Indic script,
  the app moves them into your language's script.
- Numbers as digits now works for Turkish too (#181): "yirmi üç" becomes "23",
  "yüzde on" becomes "%10". Small numbers without a unit stay as words.
- Canary 1B v2, NVIDIA's large speech model for 25 European languages
  (#112). The setup guide recommends it for Slovenian, Latvian, Danish,
  Romanian, Lithuanian, Swedish and Finnish on phones with 4 GB of memory
  and a Pixel 6a's speed (6 GB if somewhat slower), where it makes clearly
  fewer mistakes than Parakeet Ultra (Latvian: 18 % of words wrong against
  24 %). Greek and Dutch, where it also beats Ultra, get Cohere Transcribe 2
  Nano on every phone that fits it (#240). It takes about twice as long
  to transcribe (#117) and is a 670 MB download (#114), so other phones
  keep Parakeet Ultra. Pick the language it should listen
  for; it can't detect it. Its vocabulary has no Greek final sigma (ς);
  the app puts it back where the model marks the gap, about two times in
  three.
- Whisper Large v3 Turbo can be set to Hebrew and Urdu (#104). Left on
  auto-detect, it wrote some Hebrew in Arabic or Persian script (12 of 200
  test sentences) and transcribed Urdu much worse (39 % of words wrong
  against 26 % with Urdu set).
- Whisper Large v3 Turbo can be set to Indonesian (#173), in Settings or by
  an app asking for Indonesian. Left on auto-detect, it took some Indonesian
  recordings with people talking in the background for Icelandic (14 of
  200), twice as often with "Reduce background noise" on.
- In debug builds only, for now: an opt-in notices check (#190). If you say
  yes on a card on the Dictate tab (or turn on Settings → About → Notices),
  the app fetches one small file from its GitHub repository about once a
  day, when you open it, and shows a notice you can dismiss. It sends
  nothing about you or your phone, stays quiet when GitHub can't be reached,
  and is off until you turn it on. Release builds don't have it yet.
- In debug builds only, for now: the noise reduction, voice isolation and
  voice-check models (#192) can be downloaded the way engines are (about
  71 MB from the app's engines repository, each file checked against its
  pinned SHA-256), and a recorded voice is tied to the exact model files it
  was made with: after a model change it is kept but not used until you
  record it again or delete it. Recording your voice now waits until no
  dictation has the microphone, turns dictations away while it records, and
  gives up if the microphone stops sending audio. Release builds download
  nothing new.
- Voice isolation, still off in release builds, runs its model at audio
  priority (#193), so in apps that use Marmalade as their speech service it
  keeps up more often instead of switching itself off: on a Pixel 6a it
  switched off in about a third of those dictations instead of two thirds.

### Changed
- Dictate's Clear, Transcribe and Copy are icon buttons in the wordmark's
  colour (#276): cream in dark mode, the wordmark's orange in light. Transcribe
  uses an audio-file icon, no longer the upload arrow that looked like saving.
  Each has its name for TalkBack. The names don't fit beside the icons in every
  language at 360 dp, so there are no visible labels.
- Marmalade STT is now licensed under the Apache License 2.0 instead of MIT
  (#263): `LICENSE`, NOTICE.md, the README, the store descriptions and
  Settings → About → Open-source licenses say so. Apache-2.0 adds a patent
  grant and says plainly that the licence gives no rights to the project's
  name. Releases up to 1.2.3 stay MIT. The voice keyboard fixes contributed
  under MIT in pull request #23 keep their MIT notice, in NOTICE.md and as
  their own entry on the licences screen.
- Engine cards show speed and accuracy as bars only (#227): speed on this
  phone once, then accuracy in each of the languages you speak, on the
  Engines tab's cards and rows, in an engine's details and in the setup
  guide, whose shorter cards under Other engines show them too. The words
  ("Great", "Fast on this phone"), the traffic-light colours and the "May be
  slow on this phone" pill are gone. A language an engine was never tested
  in shows empty bars and "?" instead of another language's rating, and a
  language it can't write shows "Doesn't transcribe …" instead of bars.
  TalkBack reads each meter, e.g. "Accuracy in Greek: 3 of 5". The best
  engine for a language shows at least 3 bars, unless its error rate is over
  15 % (2 bars at most) or 20 % (1 bar). The engine
  in use shows just "✓ In use", without the coloured outline.
- Whisper Large v3 Turbo is no longer recommended or picked for you in any
  language (#264): it isn't made for phone processors and is slow on most
  phones. Where it is the only engine for a language (Hebrew, Catalan,
  Norwegian and 35 more), the setup guide and the Engines tab show it as "The
  only engine for Hebrew", still ready to download, its speed bar showing
  it is slow; on a phone too small for it, setup says "No engine for Hebrew
  fits this phone" and recommends an engine for your other languages or
  English instead. With Hebrew and English both chosen, setup recommends
  the English engine and shows turbo beside it. Any engine too big for the phone's memory now says "May
  not fit this phone's memory" on the Engines tab. A phone already using
  turbo keeps it.
  Marathi and Swahili now get Omnilingual ASR, and Korean and Chinese in
  Traditional characters keep Cohere Transcribe 2 Nano on phones with less
  than 4 GB of memory, in a leaner mode (on about 2.8 GB or less, marked as
  maybe not fitting the phone's memory), where they got turbo before.
- Estonian now gets Canary 1B v2 on phones it fits, where it makes fewer
  mistakes than Parakeet Ultra (#261: 15.7 against 17.7 % of words wrong
  on FLEURS).
- The quality markers for Canary 1B v2 and Canary 180M Flash now come from
  the files the app downloads (#251), not from earlier builds of them. One
  marker moves: Parakeet Ultra in Finnish rates 3 stars instead of 2. The
  engines recommended for each language and phone stay the same.
- Granite Speech, a developer engine, is retired (#240): it is no longer
  offered to phones that don't have it. A phone that has it keeps it,
  listed and working as before, and can finish a download it started.
  Removing that unfinished download asks first, as removing the engine
  does, since it can't be downloaded again (#252).
- The voice keyboard now stops on its own when you sound finished (Smart
  Turn), as other apps already did (#235): a tap starts it, and tapping
  again always stops it at once; holding the mic is still push to talk.
  Its end then types your words and the voice keyboard stays open (#260):
  if it stopped too soon, tap the mic and go on; ✓ or the keyboard button
  takes you back to your keyboard. If you chose Tap to stop in Settings → End of speech → Voice keyboard, you keep
  it; anyone who never chose gets the new default. The choice dialogs now
  mark the default.
- A download that can't reach its server, or stalls, now says so quickly
  and keeps trying by itself (#233). "Can't reach the download server.
  Still trying" shows when a server takes no connection in 10 seconds (it
  used to take up to about 6 minutes to say anything when a network
  silently dropped the connection), or takes the connection but doesn't
  answer in 25 seconds, as a network that filters it does; the blocked
  server is named once known. "Download stalled. Still trying" shows when
  a download gets no data for 20 seconds. A slow connection isn't called
  unreachable, and a slow download never times out while data is still
  arriving. "Can't reach" goes away as soon as a connection is made, or,
  once it names a server, when that server answers or data flows again,
  so it no longer flickers off with each retry; "stalled" goes when data
  flows again. After an hour without any data the download stops with its
  error and Retry, as before. A secure-connection failure (a wrong clock,
  a network that intercepts it) is retried a few times and then says so,
  as before.
- The voice keyboard has a new look (#228), after the Marmalade Assistant:
  one family of keys in the Marmalade colours, in light, dark and High
  contrast. The mic is a quiet disc until it listens; listening puts a ring
  round it (in the Marmalade theme, orange in light mode and toast in dark
  mode; the other themes use their own colour), and holding it to
  talk fills it. Back to keyboard is now a keyboard key instead of ✕, and
  it and Done are plain icons in the same ink. The status moved under the
  mic as one line that also says what a touch does: "Paused · Tap to talk,
  or hold", "Listening · Tap to stop", or "· Stops when you're done" when
  your end of speech ends listening by itself (at large font sizes the
  line keeps just the status, so the panel never changes height). The
  live preview's text is a little smaller (about 1 sp, still following
  your font size), so the panel ends up 2 dp lower than before. The
  Dictate screen's mic and the speak-now popup's mic have the same new
  look.
- The speak-now popup other apps open with their mic button now looks and
  works like the voice keyboard (#242). Your words are on top, then ✕
  (Cancel), the mic and ✓ (Done), then the same status line under the
  mic: "Listening · Stops when you're done". The "marmalade" name, the "Speak
  now" heading and the status line above the mic are gone; "Speak now",
  or the app's own prompt, shows where your words will appear. A tap on
  the mic still stops and sends the text, and pressing and holding it
  still locks listening for long dictation. Locked, the popup now keeps
  every finished sentence in view above the one you're saying (up to five
  lines, three in landscape, then it scrolls), instead of clearing them at
  each pause. When the app asks a question ("Which contact?"), it now stays
  in view above your words instead of disappearing as you speak.
- Back now closes the speak-now popup and its microphone at once, without
  waiting for Android to tidy up (#242). On a popup showing a problem (such
  as "Didn't catch anything"), Back now gives the app that problem's answer,
  as ✕ does, instead of "cancelled".
- A model download that can't reach its server now says which server and
  why (#215, from GitHub #11): it couldn't be found (offline, or an ad
  blocker, DNS filter or Private DNS blocking it), it refused the
  connection (a firewall or VPN app, or the network), it didn't answer, a
  secure connection failed, or it answered with an error or a page that
  isn't the file. The message names the host to allow, for example
  `release-assets.githubusercontent.com`, GitHub's download server, which
  some blocklists have blocked. In the F-Droid and GitHub builds it adds that
  the files can be downloaded elsewhere and added with Import files. The
  retries and their timing are unchanged.
- "New line" and "new paragraph", and a line-break snippet, also leave out
  the period the engine puts right before them, so "Hello. New line.
  World." gives "Hello" and "World." on two lines. A question mark,
  exclamation mark, comma, a period you say ("period new line"), the
  period of a snippet's text or of an abbreviation like "a.m." or "U.S.",
  and a period already in the text stay (#99, GitHub #4).
- Settings → Recognition language (#205): the default is now called "Phone
  language", and a new "Detect automatically" lets engines that can work
  out the language do so, for people who switch between languages. If you
  had picked "Auto", you get Detect automatically. When the engine in use
  can't be told the language (Parakeet Ultra), the setting now says so, and
  names the recommended engine when that one can.
- The QUALITY stars compare each engine with the best one for your language,
  and Cohere Transcribe 2 Nano is now the best in Greek and Vietnamese
  (#202): Canary 1B v2 drops from 3 stars to 1 in Greek, Nemotron 3.5 and
  Whisper Large v3 Turbo from 3 to 2 in Vietnamese, Qwen3-ASR to 1.
- Whisper Large v3 Turbo fits phones with 6 GB of memory (#58). There it
  now runs in a leaner mode: about 1.7 GB instead of 2.3 GB, at about a
  quarter more time per sentence, with the same text. The setup guide
  still recommends it for the languages only it covers (Turkish,
  Norwegian, Hebrew, Urdu, Thai, Indonesian and others), now marked as
  possibly slow instead of low on memory. Phones with 8 GB or more run it
  as before. On Korean phones too small for Cohere Transcribe 2 Nano (3 GB
  or less; Chinese ones too, if set to Traditional characters), where
  Qwen3-ASR doesn't fit either, the setup guide now recommends Whisper
  turbo instead, as it needs less memory.
- Dictation picks up far fewer words from people talking nearby (#176). On
  phones without the platform's automatic gain control (Pixels among them),
  the app's own gain no longer climbs back within seconds of you pausing,
  so a colleague talking more quietly nearby isn't lifted to your level.
  In our tests on recorded office and call-centre audio, Parakeet Ultra got
  13 to 15 points fewer words wrong (office: 42 % → 28 %), and every engine
  improved. With someone else talking, a dictation can end a little later,
  and after loud speech a soft last word is lost a little more often.
- Music, podcasts and videos pause while you dictate and carry on when the
  microphone closes (#134, GitHub #19), whether they play through the
  speaker or headphones: in Dictate, the speak-now popup, the voice keyboard
  and when another app asks for speech (on Android 16 only while Marmalade
  STT is the phone's speech recognition service, as the setup guide sets
  it: Android lets only apps in the foreground pause others' media, and
  counts the chosen service as one). The microphone also turns on the
  phone's echo cancellation where it has one, so what the phone plays itself
  (a game, a video) is less likely to end up in the text.
- Canary 180M Flash transcribes in under half the time (#117): on a Pixel
  6a a 20-second sentence's text now appears 3.2 seconds after you stop
  speaking instead of 7.6. Same model, and as accurate on our test sets.
  A new install downloads the faster files. One from before keeps working
  as it was, and the Engines tab offers it "Update" (#119). Until then the
  setup guide and the speed meters count the files it has, and updating
  gives it a fresh chance on a phone where it had fallen behind.
- Parakeet Ultra is more accurate outside English and a 400 MB download
  instead of 670 MB (#119). In our tests in its 24 languages besides
  English it got about a fifth fewer words wrong (13 % against 17 %; Maltese
  19 % against 32 %), and slightly fewer in English. It transcribes as
  fast as before or a little faster, and needs less memory, so phones with
  4 GB of memory now run it at full speed and 3 GB phones can run it too.
  If you already have it, nothing changes until you choose: the Engines tab
  offers "Update: more accurate, smaller", which asks first (showing the
  size), downloads the new files and then deletes the old ones, waiting
  until you aren't dictating. Until then the old files keep working.
- Engines downloaded before their files changed format are offered the
  new files the same way (#119): Parakeet 110M, Nemotron 3.5 and Qwen3-ASR
  installed before they moved to the faster-loading format (#78) show
  "Update" in the Engines tab. Nothing downloads until you tap it and confirm.
- With Parakeet Ultra more accurate, the setup guide no longer recommends
  Canary 1B v2 for Czech, Croatian, Slovak and Estonian (#119).
- On the Dictate screen, Clear now sits on the left and Copy on the right,
  so a thumb reaching for Copy no longer lands on Clear (#126). Clearing
  shows "Cleared" with Undo, which brings the text back.
- Whisper Large v3 Turbo is no longer offered for Bengali (#108, GitHub
  #15). Left to detect the language, it took most Bengali for Gujarati or
  Hindi and wrote it in their scripts; set to Bengali, it got nearly every
  word wrong (87 % on our test set). No engine in the app transcribes
  Bengali now, and the setup guide says so.
- Whisper Large v3 Turbo is no longer offered for Malayalam, Amharic,
  Georgian, Khmer, Lao, Burmese, Assamese and Sindhi (#108). Even set to the
  language, it wrote almost nothing right in them: a letter or two, a
  repeated syllable, or another script (Lao in Thai, Assamese in Gujarati).
- Whisper Large v3 Turbo is no longer offered for Nepali and Punjabi
  (#108). Set to the language it writes the right script, but spells words
  by their sound, as in Bengali; left to detect, it wrote most Nepali in
  Gujarati script and most Punjabi in Hindi's.
- The app's speech library can no longer run shell commands: code from a
  bundled library that could (unused by the app) is removed, along with a
  debug file that served no purpose on Android (#129).
- Long dictations show more of their text (#135, GitHub #20): the live
  preview in the voice keyboard and in the speak-now popup now shows up to
  five lines, then scrolls, keeping the newest words in view (three before).
  The keyboard panel is five lines tall from the start, so it never changes
  height while you speak; it is still a little lower than Android's own
  keyboard. With the phone sideways both keep three lines. At large font
  sizes the lines are no longer cut: at the largest, the keyboard showed two
  and a half of its three.
- Every build is checked for telemetry (#145). It fails if a telemetry,
  analytics or crash-reporting library, or the telemetry client that ONNX
  Runtime ships from version 1.29 on, would end up in the app. Before each
  release, the release build runs on an emulator, which checks that the app
  sends nothing at all through setup, dictation, the voice keyboard and
  other apps' speech requests, and that a model download reaches only
  GitHub.
- The telemetry check now covers ad libraries too, reads every file in the
  app (images, texts and other resources as well as code), and fails if a
  library adds a permission or a component that starts on its own without
  someone reviewing it first (#151). Marmalade TTS has the same checks.
  The checks also test themselves before every unit-test run (#157), so a
  change that stops one catching something fails the build.
### Fixed
- Setup's last step said "Some steps are still open" while every row it
  showed was ticked, when FUTO Keyboard is installed but can't say which
  voice input it uses (#270). Such a FUTO has no row there, so it no
  longer counts as open.
- Back from an engine's license (Engines → Show more → License) works with
  the Back gesture (#278). The gesture left you on the license however many
  times you tried; now it returns to the engine's details, as the Back
  button already did.
- The phone's Back (the gesture or the button) on the voice keyboard keeps
  what you said while it listens (#271): it finishes as ✓ does, the words
  go into the text box, then your keyboard comes back. Before, Back closed
  the keyboard and threw the words away. With nothing being dictated, Back
  works as before.
- The voice keyboard no longer writes your words twice when the app changes
  its text box while you speak (#238). A web page that rewrote the text under
  what you were saying (as rich web editors do when they redraw) got the
  next words a second time, at the start of the box; Cancel couldn't take the
  words back either. And when an app selected text in the box as it reset
  it while you spoke, your next words replaced the selected text and came
  twice; now they go after the selection.
- The voice keyboard no longer writes words you already sent back into a web
  chat box (#258). When a web page's Send emptied its box itself while you
  kept talking, your next words brought the sent message back with them; now
  only the new words follow. Apps that reset the box on Send were already
  fine (#161).
- The speak-now popup now stops listening after 10 minutes, as other
  apps' background requests already did (#257): pressed and held to keep
  listening, it could keep the microphone and the screen on until you
  closed it. It then shows "Finishing" and sends what it heard.
- The screen no longer turns off in the middle of a long dictation (#248,
  GitHub #35). While the Dictate screen, the voice keyboard or the
  speak-now popup is listening, the screen stays on; once listening stops,
  it times out as usual. Before, the screen timeout ended the dictation.
- Quieter speech straight after louder speech is no longer dropped after its
  first second or so (#239).
- Chinese and Japanese text no longer gets a space after a full-width
  comma or full stop before the next character (「你好， 世界」 is now
  「你好，世界」), whatever the phone's language (#234). X-ASR wrote one
  after every comma.
- Your replacement dictionary and snippets now apply in the voice keyboard
  however you leave it (#223, GitHub #16). Until you finish, the dictated
  text sits in the text box unfinished, and switching to another keyboard
  (with the keyboard switcher, or while holding the mic for push to talk)
  kept it exactly as heard. That happened in every End of speech mode that
  keeps text until you finish (Tap to stop, End word, push to talk), also
  when another keyboard's mic key opened ours. The keyboard now shows the
  text already cleaned up while you dictate: replacements, snippets,
  numbers as digits and capitals appear as you speak. A spoken punctuation
  mark shows already cleaned up too, after the mark or space before it
  ("Hello.?" until you finish, then "Hello?"); only a command that deletes
  words, like "scratch that", still shows as heard until you finish.
- Dictated text no longer disappears when you finish in apps whose text box
  clears itself as soon as it is empty, as reported for Google Gemini's chat
  box (#226, GitHub #22). The keyboard took out its unfinished text and then
  wrote the finished text as two separate edits, so for a moment the box was
  empty, and such a box threw the dictation away. The keyboard now replaces
  the unfinished text with the finished text in one step, and a "scratch
  that" or a filler while you speak no longer empties the box either.
  Thanks to Kenny John Jacob, who found the cause and wrote the fix (GitHub
  pull request #23).
- Apps that reset their text box while you dictate with the voice keyboard
  no longer get the unfinished words twice, as in "Hello world, this is
  Attack Hello world, this is a test." (#223, from #130). A "scratch that"
  said after such a reset deletes the right words. If an app moves you to
  another text box while you speak, the words heard so far may stay in the
  first one.
- Opening the app from a notification, from the voice keyboard's or the
  speak-now popup's "Open Marmalade STT", and then from its icon no longer
  opens a second, empty Dictate screen on top of the first: the app comes
  back as you left it, text and all. The same went for a notification tap
  while the app was already open. And with the app open in the
  background, a speak-now popup opened by a keyboard (or another app that
  starts it in a new task) no longer shows the app's Dictate screen behind
  it, or leaves you there when it closes (#220).
- Sharing the same audio file to the app a second time now transcribes it
  again: with some sending apps, the second share only brought the app to
  the front. A shared file now always opens in the app's own window, and
  Back returns to the app you shared from (#219).
- A snippet whose text ends in a full stop, "!" or "?" no longer gets the
  recogniser's full stop after it too: "Signature. Thanks." with the
  snippet `signature` → "Best regards." gave "Best regards.. Thanks." (#214).
- A snippet can now be just a line break: Save stayed greyed out when the
  text to insert had no letters. The Snippets list shows it as "Line
  break" (#99, GitHub #4).
- A snippet whose text is only a line break now works like saying "new
  line", in any language: "Bonjour. À la ligne. Le monde." with the snippet
  `à la ligne` gives "Bonjour" and "Le monde." on two lines, where it gave
  "Bonjour. ⏎. Le monde." with a stray period after the line break. Two
  line breaks work like "new paragraph". The spoken commands are English
  only, so this is the way to get a line break in other languages; the
  Snippets and Replacement dictionary help now say so (#99, GitHub #4).
- An engine whose files "Check files" found damaged is no longer loaded for
  dictation: its card offers "Download again", and the engine stays marked
  damaged after a restart and through a repair download that is paused,
  fails or is removed, until a full download or import replaces its files
  or a later check passes (#217).
- After a change of the phone's language, an engine that listens for it,
  such as Cohere Transcribe 2 Nano or GigaAM Multilingual, no longer loads
  again before each dictation (#210). Between dictations it went back to
  the old language until the app restarted.
- "Remove filler words" no longer turns "uh huh" (yes) into "huh" when an engine
  writes it with a space instead of a hyphen, as Cohere Transcribe 2 does.
- The capital at the start of a sentence follows Turkish and Azerbaijani
  spelling (#182): "iki" becomes "İki", not "Iki". The same goes for
  dictionary replacements that take a capital.
- Whisper Large v3 Turbo no longer sometimes writes a whole sentence over
  and over (#177). Its guard against repeating itself only caught short
  phrases, so one Turkish sentence came out eleven times and took nearly
  three times as long. Now repeats of any length are caught, and the
  sentence is written once.
- Pressing Send in a messaging app while the voice keyboard is still open no
  longer puts the message back in the box (#161, GitHub #26). The app took
  the text and cleared its box, but the keyboard didn't know: the words kept
  coming back as you went on, and in full again when you tapped Done. Now
  what the app took stays out, and only what you say after it is written.
- Tapping Done on the voice keyboard no longer sometimes loses what you
  dictated (#161). The keyboard handed you back to your own keyboard so
  quickly that the app could close the connection before the text arrived,
  and dropped it: on a Pixel 6a with FUTO Keyboard that happened in 2 of 3
  tries. The keyboard now waits until the app has the text.
- If a phone's noise suppressor or automatic gain control fails to turn on,
  dictation now goes on without it instead of failing to start (#134).
- In the voice keyboard's automatic end-of-speech modes, saying only
  "scratch that", "new line", "new paragraph" or a spoken punctuation mark
  no longer closes the keyboard (#163). The command is applied and the
  keyboard keeps listening; the first words you dictate end it, as before.
  The speak-now popup and other apps' voice requests now follow the same
  rule (before, a spoken "comma" on its own ended them).
- Whisper Large v3 Turbo's Hindi words for noise, 「प्रवाद」 and 「प्रूप」,
  are removed when the mic heard only silence, as "Thank you." is in
  English, also when repeated (「प्रवाद प्रवाद」) (#160). A stock phrase
  repeated from silence ("Thank you, thank you.") is removed too.
- In Tap to stop and End word, the stock phrases a speech model writes for
  silence or noise ("Thank you.", "Thanks for watching!") no longer end up
  after what you said (#158). Each pause in your speech is now checked on
  its own before the parts are joined, as with Pause.
- Long dictations no longer end in made-up words (#77). The app splits
  speech that runs on past what one transcription takes (28 seconds; 21 for
  Whisper Large v3 Turbo in Hindi), and the room's echo after your last
  word could then be transcribed on its own: turbo wrote 「प्रवाद प्रवाद」
  for it in Hindi. And when turbo starts a sentence over after finishing and
  gets stuck repeating it (「…しています。昆虫学者は」), the unfinished
  start now goes. Words you really say twice stay.
- A download that doesn't fit now says how much storage to free up (#155),
  and starting a second download while one runs counts the space the first
  still needs. Before, both could start with room for only one and stop
  part way when the storage filled up.
- An engine too slow for the phone can no longer fall behind you without
  limit (#154). Once it is 30 seconds behind, the mic stops, everything you
  said until then is still transcribed, and the app says the engine is too
  slow and a smaller one will keep up (in the keyboard once it has
  finished). Before, the audio waiting for it kept growing for as long as
  you talked, and so did the wait for your text.
- Model downloads no longer tell GitHub your phone's model and Android
  build (#142). They used Android's default User-Agent, which names both;
  every download now says only "MarmaladeSTT".
- Cancelling a download, or removing its engine, while the app is still
  connecting takes effect at once (#142). On a stalled network it waited up
  to 45 seconds for the connection to time out, with the download still
  showing and Remove doing nothing meanwhile.
- Removing an engine while it is loading or transcribing waits until it
  has finished before deleting its files (#142), instead of deleting files
  the model was still reading.
- Leaving the Engines tab right after tapping Remove no longer stops the
  removal halfway (#142). The files stayed, with no message, if Back came
  while the removal was still waiting for a download to stop.
- Tapping Done on the voice keyboard while the model was still loading
  (after you closed the keyboard and opened it again quickly) no longer
  leaves the microphone on, with the keyboard stuck on "Finishing" and
  still typing what it heard (#140). It stops as soon as the model is ready.
- Another app using speech recognition can no longer end your dictation in
  the voice keyboard, Dictate or the speak-now popup by stopping its own
  request (#140).
- Closing the speak-now popup while the model loads and opening it again
  right away no longer says the recognizer is busy (#140). The same goes
  for hiding the voice keyboard mid-load and opening the popup. It waits for
  the load instead.
- With Keep engine ready off, the speech model is freed after another app
  cancels its request (#140). Before, it could stay in memory (up to about
  1 GB) until something else freed it.
- Another app that starts listening at the moment you open the voice
  keyboard, Dictate or the popup now always gives way (#140). It could make
  your session busy, or run a second microphone and model beside yours.
- An unexpected failure while the recognizer starts or runs now ends the
  speak-now popup's or another app's request with an error instead of
  closing the app (#140). The keyboard and Dictate already did this.
- Running out of storage during a download no longer throws away what was
  already downloaded (#142). After you free up space, Try again continues
  where it stopped; "Remove download" still deletes it.
- A damaged settings file no longer makes the app, the voice keyboard and
  speech input for other apps close on every start until the app's data is
  cleared (#141). The settings go back to their defaults instead.
- A speech model that is installed but fails to load is no longer reported
  as missing (#141): the speak-now popup says the model couldn't be loaded
  and offers Try again instead of asking you to download it, and apps get
  a general error instead of "language not available". A failure while
  setting up the session's voice detection now shows as the same error
  instead of an unhandled crash.
- Nemotron Streaming no longer builds a second voice detector it never
  uses on every recording (#141).
- Another app's request that brings its own audio no longer gets your
  snippets and replacement dictionary (#139): such a request needs no
  microphone permission, so any installed app could have read your snippets
  out. It gets the general cleanup (punctuation, numbers, capitals). Your
  snippets and dictionary still apply whenever you speak into the
  microphone, for other apps too.
- The speak-now sheet stops listening and returns nothing as soon as
  another app opens a screen over it (#139). Before, some screens could
  keep it listening unseen.
- A request another app sends to a different engine than the active one
  (by asking for another language) is now cleaned with that engine's
  rules (#139). With Parakeet Ultra active, a Korean request to Qwen3 could
  end in a stray `<|endoftext|>`, and Qwen3's typical phrases in silence
  weren't removed.
- An app sending its own audio marked with Android's default encoding no
  longer gets an audio error (#139): it is read as 16-bit PCM.
- When the microphone stops working mid-recording (reported after unplugging
  a wired headset, #131, GitHub #21), the app now reopens it, on the
  phone's own mic once the headset is gone, and keeps listening: a failed
  read or 3 seconds without audio triggers it. If reopening fails, or the
  microphone keeps failing within a second of each reopen, it shows the
  microphone error. Stopping no longer waits for a stuck microphone,
  which could make Android report the app as not responding.
- Whisper Large v3 Turbo writes whole sentences in Tamil, Armenian, Thai,
  Kannada, Telugu, Marathi and Gujarati (#108). Its text in these scripts
  takes many more pieces per second than in English, and it stopped after
  224 of them: in Gujarati after about five seconds of speech, now after
  about ten. The longer limit applies when the language is set under
  Recognition language, and on Auto when it is the phone's language (#127;
  Hindi's longer limit too). Turbo also now takes Kannada, Telugu, Marathi
  and Gujarati as set: left to detect the language, it took most Kannada
  and Telugu for Tamil and wrote them in Tamil script. Tamil, Armenian and
  Thai it hears right by itself, so set to one of them it still detects the
  language, and English said in between comes out in English: held to Thai
  it wrote 91 % of English words wrong, held to Tamil 44 %.
- On Samsung phones the setup guide no longer sends you to search Settings
  for "Voice input" (#97): Samsung's Settings has no such choice, and the
  search lands on Samsung Keyboard. The speech recognition step now offers
  the Marmalade voice keyboard, with Samsung's own menu names, and a
  one-time adb command you can copy.
- Parakeet Ultra now writes the Greek final sigma (ς) (#105). Its
  vocabulary has none, so it left a gap where the letter goes, which the
  app dropped: 38 % of words came out wrong on our Greek test set, now
  30 %. Canary 1B v2 and Whisper Large v3 Turbo are still much more
  accurate in Greek (19 % and 16 %).
- Two words no longer run together where Parakeet Ultra met a quotation
  mark or dash it can't write, as it did in some Ukrainian and Russian
  sentences ("означаєцивільний" is now "означає цивільний") (#105).
- Canary's internal markers such as "<|startofcontext|>" can no longer
  appear in the text (#105).
- Canary 180M Flash no longer gets stuck repeating a letter or word, and
  makes fewer mistakes in English (#111): 6.3 % of words wrong on our four
  English test sets, down from 7.5 %, and no loops in 1,350 test recordings,
  where there were 6. It was fed the words it had already written at the
  wrong positions. It no longer loops in Spanish either; otherwise its
  Spanish, German and French make about as many mistakes as before.
- When Whisper Large v3 Turbo gets stuck repeating a word or phrase, it now
  stops after a few repeats instead of running on to its limit, so the text
  arrives sooner after you stop talking (#104). Short repeats were already
  removed from the text; now a repeated sentence goes too.
- In the setup guide, scrolled text no longer runs right up under the
  progress bar at the top (#123).
- Dictation with Nemotron 3.5 Streaming no longer takes ever more memory
  while it hears speech without a break (#150): constant talking, or steady
  noise the app takes for speech. The copy of the audio kept for judging
  quiet speech grew by about 38 MB every 10 minutes; it now holds at most
  about 30 seconds.
- A long dictation with Smart Turn that never pauses for long no longer
  takes ever more memory (#144). The copy of the audio kept for judging
  quiet speech grew by about 38 MB every 10 minutes; it now holds at most
  about 30 seconds.
- Stopping dictation at the moment the app reopens a lost microphone (a
  headset unplugged, say) no longer loses up to the last tenth of a second
  of speech (#144). A microphone that keeps delivering nothing no longer
  keeps a processor core busy until the app reopens it.
- The A/B benchmark (Developer settings) now splits a take as dictation
  does (#144). On phones whose microphone has no automatic gain control, a
  near-silent end after a long utterance is skipped instead of
  transcribed; and no piece is longer than dictation would decode.
- With Smart Turn, a near-silent moment after speech that ran past 28
  seconds without a pause can no longer come out as made-up text when you
  keep talking for another 28 seconds (#144). It was already skipped when
  the turn ended normally.
- With Smart Turn, quiet speech (a soft voice, or far from the phone) that
  goes on past 28 seconds without a pause is no longer dropped from the
  turn's end (#144). Everything after the first 28 seconds was skipped as
  if it were silence.

## [1.2.3] - 2026-10-27

### Changed
- Short voice commands from other apps end with Auto-stop after a pause,
  not Smart Turn (#120, #124): commands from apps that record their own
  audio, such as Waze, and searches. A command has no pause to think in,
  so Smart Turn's extra check at its end gains nothing (it costs more on
  slower phones). Longer speech keeps Smart Turn. Once you choose an End
  of speech for other apps in Settings, your choice applies to these too.

### Fixed
- Waze's voice commands finish soon after you stop talking, not 10 seconds
  in (#124, GitHub #7). Waze stops listening when the recognizer reports
  the end of speech, and asks for several sentences in a row, where
  Marmalade STT reported it only when the whole request ended (Waze's own
  10 s limit). Apps that ask for several sentences now hear the end of each
  one as soon as it is detected, before it is transcribed.
- Where the chosen engine can't keep up with the audio an app streams to
  it, the words shown while speaking are skipped to catch up, as they are
  for the microphone (#118).

## [1.2.2] - 2026-10-24

### Fixed
- Apps that stream their own audio, such as Waze's voice commands, get
  their text at the end of speech (#116, GitHub #7), on phones fast enough
  for the chosen engine; slower ones still lag (#118). Waze keeps its
  recording open for 10 s, and the result only arrived when it closed it,
  4–6 s later than needed. The End of speech setting (Smart Turn or
  Auto-stop) now ends these requests as it does the microphone's. A
  recording handed over as a file is still transcribed to its end. The
  audio format such an app sends is now read whatever number type it uses:
  Waze's sampling rate was ignored (16 kHz assumed).

## [1.2.1] - 2026-10-23

### Fixed
- Apps that use Android's speech recognizer, such as Duolingo, were still
  refused most of the time with Marmalade STT as the phone's speech
  recognition service, before it could listen (#96, GitHub #1). Android
  checks the asking app's microphone permission from inside Marmalade STT,
  and that check failed whenever Marmalade STT wasn't allowed to see the
  app (Android 11+). It can now see apps with a launcher icon and
  accessibility services, as it already could keyboards (Pixel 6a, Android
  14: 30 of 30 requests answered, by name and as the default service,
  where 0 of 10 were before). Marmalade STT doesn't list or read your
  apps.

## [1.2.0] - 2026-10-23

### Changed
- On phones with 6 GB of memory or more, the speech engine stays loaded
  for five minutes after you last used it, so opening the voice keyboard or
  the speak-now popup again within that time starts listening without
  loading the model again (Pixel 6a, Parakeet Ultra: the first words show
  1.2 s after opening the keyboard instead of 3.3 s). Only the model stays
  in memory: nothing listens and nothing runs. It is freed sooner if
  Android runs short of memory or you pick another engine. Smaller phones
  free it right away, as before (#91).
- Text appears sooner when you stop speaking: the speech is transcribed
  during the pause, while the app waits to be sure you have finished,
  instead of after it (Pixel 6a, Parakeet Ultra: 2.2 s → 1.6 s in Dictate,
  2.1 s → 1.6 s in the speak-now popup). The text is the same (#91).
- With Tap to stop (the voice keyboard's default), the text after the tap
  no longer waits for the pause before it to be transcribed (Parakeet
  Ultra: 0.74 s → 0.48 s after the tap; Parakeet 110M: 0.30 s → 0.15 s).
  Transcripts are as accurate or slightly better (#91).
- The first words show while you speak about 0.3 s sooner (#91).
- The app now shares its look with Marmalade TTS: the same colours, warm
  stone dark mode, quieter grey text and lines, cards with soft shadows,
  and the same small animations, from a design library made from TTS's
  look. In dark mode buttons, switches and links are orange as in TTS; the mic,
  progress bars and loading rings stay toast. High contrast keeps its
  stronger greys and AA colours.
- The bottom bar has a thin top line and a visible selected tab in light
  mode. Screens fade between tabs and rise in when opened, setup steps
  rise in, status lines ease in on Dictate, the voice keyboard and the
  speak-now popup, and download bars glide. Other small spinners became
  three pulsing dots.
- The Pause length slider has no row of dots, a visible track in light
  mode, and a light tap at each step.
- Error text is easier to read: a deeper red in light mode and a lighter
  red in dark mode.
- Midnight, Forest and Berry no longer show Marmalade orange in the
  selected tab, chips, sliders or the "working" dots, and their section
  titles in light mode are dark enough to read easily.
- With Developer engines on, an engine's language list is in alphabetical
  order in your language, with Auto-detect first (#89).
- The selected tab's name in the bottom bar is bold (#89).
- Qwen3-ASR's description says it is recommended for Chinese and Korean,
  instead of only "the most accurate for Chinese" (#89).

## [1.1.0] - 2026-10-21

### Fixed
- Apps that use Android's speech recognizer, such as Duolingo's speaking
  exercises, failed at once ("could not recognize the input") whenever
  Marmalade STT was the phone's speech recognition service (#90, GitHub #1).
  Android refused the microphone because our app was in the background;
  Marmalade STT now opens it on behalf of the app that asked, as Android
  12 and later expect.
- Starting speech recognition again right after cancelling it no longer
  fails as "busy" while the speech model is still loading.
- The settings button next to Marmalade STT in Android's voice input and
  keyboard settings opens the app's Settings tab instead of Dictate.

### Added
- Apps that ask for a language get it: if your current engine doesn't
  recognize it, another downloaded engine that does is used for that
  request; if none does, the app is told the language isn't available
  (and the speak-now sheet says so). With "Keep engine ready" on, your own
  engine is loaded again a minute after the last such request.
- Apps can hand Marmalade STT their own audio to transcribe (Android 13 and
  later), for example a recording: any common PCM format, kept in memory
  only. Long sessions can return their text sentence by sentence.
- No app can keep the microphone or the speech engine busy indefinitely: a
  request stops after 10 minutes, and an app's own audio after 10 seconds
  without (almost) any or after an hour; what was heard is still
  transcribed.
- Your own use wins: starting the voice keyboard, Dictate or the speak-now
  sheet while another app is using Marmalade STT's speech recognizer ends
  that app's request (it is told the recognizer is busy) instead of
  showing you "busy".
- More of Android's speech-recognizer options are honoured: the number of
  results, raw text next to the formatted text, partial results without a
  trailing full stop, the pause that ends speech and a minimum listening
  time. Results report their confidence as unknown. Apps can ask which
  languages are installed.

### Changed
- Qwen3-ASR can be picked for all 30 of its languages, English included,
  not just Chinese and Korean (#88). Its card shows a rating for your
  language where we measured it, and its English one elsewhere. With a
  recognition language set, Qwen3-ASR is told that language. The setup
  guide still recommends Qwen3-ASR only for Chinese and Korean, so no
  recommendation changes.

## [1.0.1] - 2026-10-16

### Fixed
- The release build is reproducible on F-Droid's build server again, so
  F-Droid can publish the 32-bit ARM (armeabi-v7a) APK. F-Droid's build of
  1.0.0 for that ABI differed from ours only in the precompiled ART startup
  profile (`assets/dexopt/baseline.prof` and `baseline.profm`), which the
  Android build tools don't produce the same way on every machine; it
  depends on the number of CPU cores, for one. The F-Droid and GitHub APKs no
  longer include that profile. Android now learns which code to compile ahead
  of time on the phone itself, so the first few launches after installing or
  updating can be slightly slower. Nothing else changed.

## [1.0.0] - 2026-10-10

The first public release. Nothing was published before it, so this lists
the development builds' changes, newest first; a newer entry (higher up)
replaces an older one where they differ (the first builds' default engine was
Distil-Whisper Small, for example; 1.0.0's is Parakeet Ultra).

### Added
- New "High contrast" colours (Settings → Appearance): darker orange
  buttons, switches and mic, and dark brown text where the default theme
  uses orange, readable at WCAG AA in light and dark mode. The setup
  guide's first screen has an "Accessibility mode" switch to turn it on;
  turning it off brings back the colours you had, even after leaving the
  guide.
- Parakeet TDT_CTC 0.6B (Japanese), NVIDIA's Japanese Parakeet, is the
  engine for Japanese: the most accurate Japanese engine in our tests,
  and about ten times lighter to run than Whisper Large v3 Turbo, which it
  replaces as the recommendation. Phones set to Japanese get the new
  recommendation at the next start; an engine you have downloaded and use
  stays selected.
- Japanese text: a sentence without a final mark gets 「。」, and nothing
  puts a space between Japanese or Chinese sentences or capitalises a Latin
  word in them. With Parakeet Japanese, a stray 「うん」 heard in noise before
  speech is dropped (a 「うん」 reply on its own stays) and short Latin
  abbreviations are written in capitals (FBI). English spoken on a phone
  set to Japanese is left as English.
- The setup guide's keyboard step now covers every keyboard you have
  turned on, not just FUTO Keyboard: it says how each one's mic key gets to
  Marmalade, warns when another voice keyboard (such as Google voice
  typing) would win the mic keys, and has a box to try it in. The README's
  new "Works with your keyboard" table lists the keyboards tested:
  HeliBoard, Android's own keyboard, FlorisBoard, AnySoftKeyboard,
  Unexpected Keyboard, Fossify Keyboard, OpenBoard and Thumb-Key work; the
  mic keys of Gboard, Hacker's Keyboard and Simple Keyboard can't reach
  Marmalade, but Android's keyboard switcher can, and the guide says how
  (tested with Gboard on the emulator); Samsung Keyboard only offers
  Samsung's or Google's voice typing (not tested).
- A setup guide step for Android's speech recognition service: it shows
  whether Marmalade STT is the one apps get, and opens the right settings
  screen for the phone's Android version.
- The app is translated into 20 languages: German, Spanish, French, Hindi,
  Italian, Japanese, Brazilian Portuguese, Simplified and Traditional
  Chinese, Korean, Russian, Ukrainian, Polish, Czech, Dutch, Swedish,
  Turkish, Indonesian, Vietnamese and Arabic (laid out right to left),
  including the engine descriptions. On Android 13 and later each can be picked for this
  app alone in Android's app settings. The privacy policy stays in English,
  with a short translated summary above it. Download sizes use the
  language's own units and digits, as Android's storage screens do (671 Mo
  in French, 671 МБ in Russian, ٦٧١ م.ب in Arabic); English writes kB.
- With Keep engine ready on, the engine also decodes a moment of silence
  after it loads, so the first dictation's text appears a little sooner.
- Settings → Developer → Runtime tuning: ONNX Runtime's thread spinning and
  pinning to the phone's fast cores, for measuring. The default is
  unchanged; on a Pixel 8a neither made the engines faster.
- Settings → Support, as in Marmalade TTS, in both builds: Support
  development (GitHub Sponsors; voluntary and not tax-deductible), More
  Marmalade (the other apps on GitHub) and Report a bug, which moved there
  from About. Appearance is now the first section in Settings.
- Settings → Appearance, as in Marmalade TTS: light, dark or the system's
  mode, and a color (Marmalade, Midnight, Forest, Berry, or on Android 12
  and later your wallpaper's). The voice keyboard and the speak-now popup
  follow it.
- Engine cards show how fast each engine is on your phone, how good it is
  in our tests, and its languages; tap Use on an installed card to use it,
  and Show more for the details. The app measures the phone's speed once,
  in about a second, with nothing downloaded. Engines too slow for it, and
  other engines you have downloaded, are under "Other engines" as compact
  rows. The speed figures are desktop measurements scaled to a phone, each
  checked on a Pixel 8a.
- The setup guide recommends an engine for your phone: Parakeet Ultra when
  it knows your language, Parakeet TDT_CTC 0.6B for Japanese, Qwen3-ASR
  0.6B for Chinese and Korean (more accurate than Whisper Large v3 Turbo
  for Chinese, close for Korean, and about 40 % cheaper to run), Nemotron 3.5 Streaming for Hindi, Arabic
  and Vietnamese, otherwise Whisper Large v3 Turbo. On a phone short of
  memory or speed:
  Parakeet TDT_CTC 110M for English, Canary 180M Flash for Spanish, German
  and French. Whisper turbo needs about 6 GB of memory; on a smaller phone
  it is still the recommendation for the languages only it covers, with a
  warning that it may be slow or be closed by Android.
- Nemotron 3.5 Streaming is for Hindi, Arabic and Vietnamese, where it is
  as accurate as Whisper Large v3 Turbo or better and much lighter; for its
  other languages Whisper turbo was more accurate in our tests. It comes as
  one download, with text in steps of about a second.
- Settings → Recognition language: the language you speak, Auto by
  default (the phone's language). It picks the recommended engine and is
  passed to the engines that take a language hint; a card says when its
  engine doesn't know the language.
- An engine that can't keep up with your voice on this phone is marked
  slow on it from then on (Settings → Developer → Re-measure phone speed
  starts over).
- The Dictate screen says "Catching up…" when the speech engine falls
  behind your voice, and suggests a smaller engine if it can't keep up
  with this phone at all.
- Four more developer engines, all English-only NVIDIA Parakeet models picked
  from the Open ASR Leaderboard: Parakeet TDT_CTC 110M (a small, fast model,
  about 136 MB), Parakeet TDT 0.6B v2, and Parakeet Unified 0.6B in its
  offline form and as a 560 ms streaming engine. The streaming one decodes
  slower than real time even on a desktop, so it is marked slow.
- Parakeet Ultra as a developer engine: Moondream's post-trained Parakeet
  TDT 0.6B v3 (same 25 languages, lower error rates in our tests),
  converted for the app and downloaded from our own model repo,
  github.com/maxwhipw/marmalade-stt-engines.
- Developer engine: IBM Granite Speech 5.0 470M (English), also in the
  F-Droid build. It was the most accurate engine in our
  tests. Its own text is lowercase with no punctuation, so a small
  formatter we trained (7.5 MB, in the app) adds capitals, punctuation
  and apostrophes ("Björn's", "I'll"). With it, Granite's text, capitals
  and punctuation included, scored about as well as Parakeet's in our tests.
- Settings → End of speech chooses when listening stops, separately for
  the voice keyboard (Tap to stop by default: the mic stays on until you
  tap it) and for other apps and the speak-now popup (Auto-stop with Smart
  Turn by default). The auto-stop options are Smart Turn (waits until you
  sound finished, so a pause to think doesn't cut you off), a pause (the
  pause length), and Say an end word (default "over"; the word must be said
  on its own, after a pause or as its own sentence, and isn't typed). On
  the keyboard, the first end in an auto-stop mode types your words and
  closes it, as ✓ does.
- Smart Turn patience (Quick, Normal, Relaxed) sets how long Smart Turn
  waits before it decides you're done.
- Press and hold the mic on the voice keyboard or the speak-now popup to
  keep listening through every end until you tap it; the mic shows a lock.
- Smart Turn uses pipecat's smart-turn v3.2 model (8.7 MB), which comes
  with the app, so it works from the first launch with no download.

### Changed
- The speed meter on the Engines tab and in the setup guide has five
  segments, like the quality meter (#80). The top step splits in two:
  Fastest and Very fast. On a Pixel 8a, Parakeet 110M is the
  fastest and Parakeet Ultra very fast.
- An engine about as accurate as the best one we measured in a language
  gets at least three of five quality segments (Good), however hard the
  language (#80). Nemotron 3.5 now reads Good in Hindi, where it is the
  most accurate engine, and in Vietnamese, where it is within two points
  of Whisper Large v3 Turbo; Turbo's Vietnamese reads Good too.
- Parakeet 110M, Nemotron 3.5 and Qwen3-ASR download their model
  files in ONNX Runtime's pre-optimised format, which loads faster (#78):
  on a Pixel 6a, 31 to 37 % faster for Parakeet 110M, 24 to 50 % for
  Nemotron and 20 % for Qwen3-ASR, with the same transcripts. An engine you
  have already downloaded keeps its files and needs no new download.
- Whisper Large v3 Turbo, Qwen3-ASR and Canary load faster (#78): their
  model parts now load at the same time. On a Pixel 6a, Qwen3-ASR went
  from 4.9 to 4.1 s and Whisper Large v3 Turbo from 3.3 to 2.4 s.
- With Keep engine ready off, the speech engine now stays loaded while the
  voice keyboard panel, the speak-now popup or the Dictate screen is open,
  so tapping the mic again doesn't reload it (#78). The Dictate screen
  starts loading it as it opens, so its first tap doesn't wait either. The
  engine is freed once you leave.
- The setup guide needs a speech model before it moves on (#74): the steps
  after it try dictation, which can't work without one. The model step has
  no Skip, and its Next unlocks once an engine is installed (at once if one
  already is); "Skip setup" is gone. Every other step can still be
  skipped, and Back and leaving the app still work.
- Every speech engine now downloads from our own GitHub releases
  (`maxwhipw/marmalade-stt-engines`), not Hugging Face. The files are the
  same, byte for byte, so engines you already installed stay installed.
- Accessibility pass (#68). TalkBack now hears the setup guide's step on
  every page, when a download finishes, pauses or fails, and what the microphone
  permission did; buttons say whose engine they act on; screens, cards and
  dialogs have headings; the colour chips are radio buttons. Error red is
  darker (light) or lighter (dark), so it is readable. At the largest text sizes the Dictate screen, the speak-now
  popup and the engine cards scroll or stack instead of cutting off
  buttons and words. Keyboard focus is easier to see, "Show more" is
  easier to tap, and the mic's level ring holds still with Remove
  animations on. In Arabic at the largest text size, screen titles no
  longer lose their last letter. In dark mode the mic is a light toast
  disc instead of a brown one that blended into the page. The speed and
  quality meters use deeper colours in light mode and draw empty segments
  as outlines, and switches and text boxes have firmer edges. Copy and
  Clear on Dictate are dark brown instead of orange.
- Engines have shorter names: Parakeet 110M, Parakeet Japanese, Nemotron 3.5,
  Qwen3-ASR and (for developers) Granite Speech; the licenses screen still
  names the upstream models. Quality on the Engines screen is a five-step
  meter like Speed's, with "Tested in English" under it when it wasn't
  measured in your language; TalkBack reads the word ("Great"). The
  descriptions no longer advertise punctuation, and Granite's no longer
  claims to be the fastest.
- The Dictate screen's mic button is a little smaller, and the "Tap the
  microphone to start" hint is gone (the button still tells TalkBack what
  it does).
- Smart Turn's Normal patience now waits for a 1.2 s pause before it
  judges whether you're done: at 0.5 s it cut off about one sentence in
  five in our tests across 11 languages. Relaxed now waits 1.5 s.
- Whisper Large v3 Turbo and Qwen3-ASR prepare the audio for the model
  much faster: the spectrogram uses a real FFT instead of a slow direct
  transform. On a desktop CPU that makes each decode 9–16 % faster; on
  phones the gain is probably smaller. Transcripts are as accurate as
  before.
- Engine cards rate quality in your language where we tested it: Japanese,
  Chinese, Korean, Hindi, Arabic, Turkish, Vietnamese and Norwegian now
  too, besides English, Spanish, German and French. An engine is rated only
  in languages it is offered for.
- The recommendation weighs accuracy against speed: a slower engine is
  recommended only where it was clearly more accurate in our tests. After
  an update that changes the rules, the app recommends again; an engine
  you have downloaded and are using stays in use.
- Whisper Large v3 Turbo now takes your recognition language for Hindi,
  Arabic, Turkish, Vietnamese and Norwegian too, instead of guessing it. In
  Hindi that cut its errors by about a third in our tests.
- Phones with 4 GB of RAM are now recommended Parakeet Ultra. On a phone an
  engine wouldn't otherwise fit, it runs in a leaner mode: about a third
  less memory for long dictation (1.2 GB for Parakeet Ultra at the
  28-second limit instead of 1.7 GB), but slower (Parakeet Ultra about
  1.3×), with the same text. Phones with room for an engine run it as
  before.
- The engine memory and speed figures behind the recommendation are now
  measured on a Pixel 8a for every engine, at the longest utterance the app
  decodes. Canary turned out faster than estimated, Granite slower.
- Recommendations that changed with these figures: 4 GB phones get
  Parakeet Ultra (above); 2 GB phones now fit Parakeet 110M, and Canary for
  German, French and Spanish; slower phones get Canary without the "may be
  slow" mark more often. On a 6 GB phone, languages only Whisper Large v3
  Turbo covers still get it, now marked low on memory.
- An engine that fell behind on your phone no longer gives way to one
  estimated to be several times slower: the setup guide now recommends
  another engine only if it is estimated to cost no more.
- The setup guide's memory check uses what the engines really need on a
  phone, measured on a Pixel 8a, instead of desktop figures up to twice as
  high. Phones with 6 GB of RAM are now recommended Parakeet Ultra.
- Settings is simpler. The hallucination filter is no longer a setting:
  phrases an engine "hears" in silence, like "Thank you.", are removed automatically when the mic heard only silence,
  and a "Thank you." you really say stays. Spoken commands and
  spoken punctuation are one Voice commands group, with Punctuation words
  under it (it works only while Voice commands is on). Filler words, voice
  commands and numbers as digits are greyed out and marked "English only"
  while you speak another language. Recognition language says what it
  does. Smart Turn patience and the end words show only while something
  uses them, the hold-the-mic tip moved to the end of End of speech, and
  the Developer section moved to the bottom, where Re-measure phone speed
  shows only with Developer engines on. Plainer wording throughout.
- Keep model loaded is now Keep engine ready, and off by default: the
  engine is loaded when you start listening and freed afterwards, which
  saves about 0.6 to 3 GB of memory, depending on the engine (the setting
  used to say about 300 MB). Turn it on if you use voice input often.
  If you had turned it on or off yourself, your choice is kept.
- Patient mode is gone: the voice keyboard now keeps its mic on until you
  tap by default. The Dictate screen stops listening only when you tap the
  mic and adds your words at each pause.
- The pause length defaults to 1.2 seconds (it was 0.9), which cut people
  off mid-sentence less than half as often in our tests. A length you set
  yourself is kept.
- A shorter engine list: Parakeet Ultra is the default engine, with
  Parakeet TDT_CTC 110M (the light one), Canary 180M Flash, Nemotron 3.5
  Streaming and Whisper Large v3 Turbo (for the languages the others don't
  know). Canary's card says when it needs you to pick a recognition
  language.
- The A/B benchmark shows each engine's text after the same cleanup as
  dictation (filler words removed, numbers as digits, your dictionary), with
  the raw text below it, and scores the word error rate on the cleaned text.
- Speed details no longer compare the phone with a particular reference
  phone: the cards say how fast an engine is on this phone, and the details
  compare its decoding time with Parakeet Ultra's.
- The per-engine language setting is now for developer engines only;
  Settings → Recognition language replaces it.
- New app icon: the Marmalade jar with a microphone, on a deeper amber
  background than Marmalade TTS so the two apps are easy to tell apart.
- The privacy policy and the setup guide say plainly that recognition
  never uses a cloud or online speech service, Google's included, and that
  there are no API keys or accounts. The policy also covers the Support
  links, which open in your browser.

### Removed
- Engines that didn't make the cut: Distil-Whisper Small and Whisper Tiny,
  Base and Small (English); Parakeet TDT 0.6B v3 (Parakeet Ultra replaces
  it), Parakeet TDT 0.6B v2, Parakeet Unified 0.6B and its streaming form;
  Nemotron Speech Streaming (English) and Nemotron 3.5 Streaming at 320 ms
  and 560 ms, with Settings → Developer → Nemotron 3.5 chunk size.
  When you update, their downloaded files are deleted, and if you used one
  the app switches to the engine recommended for your phone.

### Fixed
- The first words are no longer lost while the speech model loads (#78):
  the mic opens as soon as you tap it, in the voice keyboard, the speak-now
  popup, other apps' speech requests and the Dictate screen, and keeps what
  you say in memory until the model is ready. "Listening" and the level
  meter show at once, and a tap on stop before the model is ready still
  gives you the text.
- "Open settings" on the setup guide's speech step no longer closes the app
  on Android 17: Settings crashed on that page and took the app with it.
  Settings now opens in its own task, and if a page closes straight away,
  Settings' home opens instead.
- The setup guide no longer says "Couldn't check" for FUTO Keyboard when
  FUTO can't report its voice input setting; it shows just the steps to set
  it yourself.
- Every link from the app into Android's Settings (speech recognition
  service, keyboards, the app's own page) checks that the page exists before
  opening it, falls back to the nearest page, and says where to go next when
  only Settings' home opened (#79). The setup guide's "Open settings" on the
  speech recognition step opens Android 17's Language & region page (it went
  to Settings' home there), Android 16's System page when Language & region
  has no page of its own, and highlights the row to tap on Android 9 to 17
  (before, the highlight only worked on Android 17). On Android 14 and
  later it no longer tries the old Languages & input page, which crashes
  Settings on Android 15 (#80); it goes to the System page instead when
  Languages can't open. The step's directions
  name the pages of your Android version: Android 13 to 16 have no separate
  Speech page, Android 11 and 12 say Digital assistant app, and on Android 9
  to 11 they say to set the assistant to None first, because Android hides
  Voice input while an assistant like Google's is set. Android doesn't let
  apps open the Voice input picker itself.
- The Engines tab and the setup guide rate an engine's quality in the
  language you set under Settings → Recognition language, not the phone's
  language (#76). Parakeet Japanese, Qwen3-ASR and Nemotron 3.5 said "Not
  rated" on an English phone even with Japanese, Chinese or Hindi chosen
  there. An engine that doesn't transcribe your language now shows its
  rating in its own main language, marked "Tested in Japanese" (or Chinese,
  or Hindi), instead of "Not rated".
- Model downloads no longer stop when the screen turns off or you switch
  apps (#74). Android 15 and later cut the network of an app in the
  background a few seconds later, so a large download on mobile data
  failed with "The download was interrupted", and so did Retry. A download
  now runs in a foreground service, and a dropped connection, such as a cell
  handover or a VPN reconnecting, is retried on its own for about 40 s
  before the guide or the Engines tab shows Retry. A Wi-Fi login page
  answering instead of the server can no longer damage a half-finished
  download.
- The setup guide's top bar no longer slides under the status bar when a
  tall keyboard, such as FUTO Keyboard, opens over its "Try it here" box.
- Italian: the engine note and the setup guide's recommendation name the
  language without "la lingua" (it read "la lingua italiano"): "Non
  trascrive in giapponese", "La nostra prima scelta per dettare in
  italiano".
- The stock phrases engines "hear" in silence are now removed in other
  languages too, not just English: Whisper's 「ご視聴ありがとうございました」,
  "Untertitelung des ZDF", "Продолжение следует...", "Gracias por ver el
  video." and their like in 15 languages, Qwen3's "system" in each of its
  languages, and Canary's "T S F". Each engine's phrases are checked only
  against that engine's text. Only an utterance that is nothing but such a
  phrase is dropped, and only from near-silent audio. Words you might
  really say on their own ("Thank you.", "Gracias.", "E aí", 「我」) go only
  from true silence (the mic's floor), so a softly spoken one stays, and
  short replies such as 「はい」 or "sí" are never dropped. Before Japanese
  speech, Whisper's 「おわり」 and Qwen3's 「システム」 are dropped like
  Parakeet's 「うん」. Sound captions in asterisks ("* Musik *") go like
  ones in brackets; other words in asterisks stay.
- Qwen3 no longer shows its internal `<|endoftext|>` marker or the text
  it sometimes writes after it.
- The setup guide and the Dictate screen no longer keep the processor
  busy while you read them. The jar mascot redrew itself on every frame,
  which held the app at 50–75 % CPU on an emulator. It now breathes twice
  and then only moves to blink: about 1 % CPU. While it listens it draws
  at half the frame rate, with the same look, and with Android's "Remove
  animations" on it stands still.
- Dictionary entries and snippets now work in Japanese and Chinese, which
  have no spaces between words: 「メール」 is found in 「連絡先はメールです」,
  and a Latin entry such as "gh" is found next to Japanese text
  (「ghのページ」). A katakana entry is still not found inside a longer
  katakana word (「メールアドレス」). In Korean, an entry is found before a
  particle (「메일을」) but not inside a longer word (「메일함」).
- The setup guide's warning about another voice keyboard being on could
  miss it on Android 11 and later: Android hides other apps' keyboards from
  an app that doesn't ask to see them.
- Whisper Large v3 Turbo no longer loses the end of Hindi sentences longer
  than about 13 seconds. In our tests on 11 to 35 second Hindi recordings,
  the word error rate fell from 39 % to 32 %.
- When Whisper Large v3 Turbo gets stuck repeating itself in English or
  Japanese, the text after you tap stop comes much sooner: it now stops at
  about as much text as that much speech can hold, instead of running on
  for up to half a minute on a phone.
- Speaking for more than about 28 seconds without a pause no longer loses
  the end with Whisper, or uses more memory than the engine's figures: the
  app now splits such speech itself, at the quietest moment just before 28
  seconds, and keeps joining the text in Tap to stop and End word.
- Cancelling dictation while Whisper, Canary or Qwen3-ASR is still working
  out the text now stops it within a moment, so the mic is ready again at
  once instead of answering that another session is running. This now
  includes the first part of the work, where the engine reads the whole
  recording: a cancel there used to wait for it, several seconds for a long
  utterance on a phone.
- Repeated text with no spaces in it, such as "xlsx.xlsx.xlsx…" or a long
  run of one letter in Chinese or Thai, is now removed like other repeats
  a recognizer gets stuck on.
- Whisper turbo no longer drops Chinese, Japanese, Korean and other
  characters that its tokenizer splits in two: one test sentence came out
  with "学方法" for "学习方法" and "电程" for "电脑程序".
  The build applies sherpa-onnx's upstream fix (#3965), which isn't in a
  release yet.
- Whisper turbo no longer stops mid-sentence in Hindi, Japanese, Arabic
  and other languages whose words take many tokens: sherpa-onnx capped its
  output at 6 tokens per second of audio, and the build now removes that
  cap.
- Picking another engine just as dictation started, or while the old one
  was still loading, could leave the old engine's model in memory until
  the app closed.
- A Pixel 8a measured its own speed as 1.7× a Pixel 8a, so every phone
  looked faster than it is and could be offered engines too slow for it.
  The reference is now the app's own measurement on a Pixel 8a.
- Text cleanup no longer damages other languages. Filler removal, spoken
  commands and punctuation, and numbers as digits are English rules, and
  now run only when you dictate English (the engine's language, else
  Settings → Recognition language, else the phone's). German "er" ("he")
  is no longer deleted as a filler. French keeps its space before
  "?", "!", ":" and ";".
- Apps that use Android's speech recognizer now see the languages of the
  engine you use, instead of US English only.
- A language an app asks for (with the "speak now" sheet or Android's
  speech recognizer) is used for that request: engines that take a
  language hint get it, and text cleanup follows it. Your own settings
  don't change.
- Patient mode no longer keeps the microphone open in other apps: the
  "speak now" sheet and Android's speech recognizer answer at the first
  end (Smart Turn, a pause or the end word).
- The live text while you speak is steadier. Words the recogniser has
  settled on stay put until the sentence is finished, and a word repeated
  at the end ("test test test", which Whisper tiny produced on half-heard
  words) shows once. With Whisper tiny about a third fewer words flicker
  in and out; the finished text is unchanged.
- On a phone too slow for the chosen engine, the text no longer falls
  further and further behind your speech: while the engine is behind, the
  live text waits (or, for the streaming engines, is worked out in one go)
  so it can catch up.
- The Parakeet developer engines no longer drift into English partway
  through a German or Spanish sentence. Each utterance now gets a moment of
  silence after it before it is transcribed, as Whisper already did. On the
  German test set this took the word error rate from 16 % to 7 %.
- After a long sentence, the finished text no longer lags far behind: the
  live text shown while you speak never holds up the final result, and
  on long sentences it only re-reads the last few seconds. On a Pixel 8a
  a 22 s sentence took 14.7 s to finish; in the simulation of that phone
  the slowest long sentence now takes 8 s, and a typical one 5.5 s.
- On phones without built-in microphone gain control (the Pixel 8a), the
  hallucination filter again recognises near-silent audio: it now judges
  the level the microphone delivered, not the level after the app's own
  gain control boosted it.
- Live text while you speak no longer flashes a recogniser loop ("E E E E
  …") or a noise caption ("(buzzing)", "[BLANK_AUDIO]") before the
  finished sentence replaces it, in the app, the voice keyboard, the
  speech-input sheet and partial results sent to other apps.
- The near-silence level that lets the hallucination filter drop stock
  phrases ("Thank you.") is now -50 dBFS, measured on a Pixel 8a. At the
  old -45, quiet but real sentences counted as near-silent.
- The first word is no longer clipped when you start talking as the mic
  opens. Every utterance now keeps 0.6 s of audio from before the moment
  speech was detected, and 1 s for the streaming (Nemotron) engines, which
  used to drop the first word of one utterance in six (padded with silence
  when the mic opened less than a second before). The A/B benchmark
  cuts takes the same way.
- Quiet speech on phones without built-in microphone gain control is
  recognised much better: the app now levels the input itself there, so
  the first word isn't lost and fewer words are misheard.
  The developer A/B benchmark levels its take the same way, and its
  results say whether it did.
- The setup guide picks up on the step it was on when the app was closed
  or killed during a first run, instead of starting over.
- The setup guide's FUTO Keyboard instructions use FUTO's real labels
  (Voice Input → "Disable built-in voice input"), and the keyboard step
  names the keyboard as Android lists it ("Marmalade voice typing").
  When another voice keyboard (Google voice typing, say) is on, the FUTO
  step says to turn it off, since FUTO's mic key may open that one instead.
- The setup guide's keyboard step warns that some phones (the Pixel)
  show a second message when you turn the keyboard on, about the app not
  starting after a reboot until you unlock, and that it's fine to tap OK.
- The setup guide's FUTO Keyboard instructions say to tap the mic again
  if FUTO closes the first time (FUTO Keyboard 0.1.30 does that once
  after Google voice typing is turned off).
- The model download bar's track is visible in dark mode, so a download
  that has barely started no longer looks almost finished.
- Dark mode no longer flashes white while the app starts.
- Dictionary rules and snippet triggers typed with a separate accent mark
  (e.g. "e" + "´") now match, for any caller of `:textproc`.
- Reproducible builds: the native library no longer embeds a build-directory
  hash that depended on the checkout path.

### Changed (early development)
- Speech recognition uses up to 4 of the phone's fast CPU cores instead of
  always 2 (never the slow efficiency cores), so text arrives sooner on
  phones that have them.

### Added (early development)
- Numbers as digits (Settings → Text cleanup → Write numbers as digits, on
  by default): spoken numbers become digits, so "twenty five percent" is
  written "25%", "nine thirty AM" "9:30 AM", "eighteen hundred dollars"
  "$1,800" and "June third" "June 3rd". Small numbers stay words ("three
  boxes", "one of them") unless a unit, time, month or label word makes
  them a quantity. Rules only, on the device, English. It matters most for
  Nemotron, Canary and Qwen3, which write numbers as words.
- Phone numbers get their dashes when you say they are one: "my phone
  number is five five five zero one four two" is written "555-0142", and
  ten digits "555-555-0142". Other digit runs ("order number 5550142")
  stay as they are.
- When a speech model gets stuck repeating one letter or word ("E E E E
  …"), the repeats are removed instead of typed. Canary does this about
  once in 200 sentences.
- Noise captions such as "(buzzing)", "(wind howling)" or "(MUSIC)" are
  removed even when they come with speech, as are the lone "( ( (" Whisper
  writes for hum. Real parentheticals like "(after five)" stay.
- Developer engines (Settings → Developer engines, off by default): the
  speech models being considered for the next default, each downloadable
  and selectable on the Engines tab. Whisper tiny.en, base.en, small.en and
  large-v3-turbo; NVIDIA Parakeet TDT 0.6B v3 and canary-180m-flash; NVIDIA
  Nemotron 3.5 Streaming (320 ms and 560 ms) and Nemotron Speech Streaming
  (English), which show text as you speak; and Qwen3-ASR 0.6B. Engines
  that take a language hint get a language setting. Distil-Whisper Small
  stays the default. Every model has an ethics review and a license entry.
- A/B benchmark (Settings → Developer → A/B benchmark): record up to 30 s
  once (kept in memory only, never saved), run it through every installed
  engine one at a time, and compare transcripts, load and decode time, RTF,
  peak memory and, with a reference text, word error rate. Copy the results
  as a Markdown table.
- Voice keyboard ("Marmalade voice typing"): FUTO Keyboard's mic key (with
  its built-in voice input turned off), and any LatinIME-style keyboard's
  voice key, open a Marmalade
  panel that listens straight away. The words in progress are shown
  underlined in the text field, and each finished sentence is typed through
  your text cleanup settings. ✓ or ✕ (or Back) returns you to your keyboard.
  The mic is on only while the panel is showing, and it pauses by itself
  after 30 s without speech (tap the mic to go on).
- Speech input for other apps: a "speak now" sheet for apps that ask
  Android for speech input (ACTION_RECOGNIZE_SPEECH), and a speech
  recognition service for apps that use Android's SpeechRecognizer. Both
  return one sentence and stop listening after 6 s of silence.
- Setup guide on first launch, and again from Settings → Setup guide. It
  walks through the microphone permission, the speech-model download, turning
  on the Marmalade voice keyboard and, when FUTO Keyboard is installed, making
  Marmalade STT FUTO's voice engine (FUTO's own confirm dialog, with a status
  check and manual steps as the fallback). Every step can be skipped
  (until #74, which made the speech model required).
- Text cleanup settings: filler-word removal, the hallucination filter (only
  when quiet / always / off), spoken commands, spoken punctuation and
  sentence capitals, with short help from the rule reference. A replacement
  dictionary editor (add, edit, delete, paste-import of `wrong -> right`
  lines, copy all) and a snippets editor. Settings are saved on the phone and
  the Dictate screen uses them from the next sentence.
- App scaffold (`app.marmalade.stt`): the Marmalade theme in light and dark,
  and a bottom-navigation shell with Dictate, Engines and Settings tabs.
- Dictate screen: tap the mic and talk. Finished sentences appear as text,
  with the words in progress shown in grey until they're final; a ring
  around the mic follows your voice. Copy and Clear buttons. Text goes
  through `:textproc` before it's added, so "new line" and "scratch that"
  work. The text is kept in memory only, and dictation stops when you leave
  the screen. Without a speech model, the screen points you to Engines.
- Speech engine: on-device streaming recognition, ported from the Marmalade
  client. Whisper runs over Silero VAD with a 100 Hz high-pass filter and
  the platform's noise suppression and gain control. Partials are re-decoded
  every 200 ms, and each pause ends an utterance. A very long utterance is
  split at 28 s, because Whisper can't decode more than 30 s at once. Each
  utterance is marked near-silent from its loudness, so `:textproc` can drop
  phantom "Thank you."s. The model loads when the app starts.
- Engines screen: download Distil-Whisper Small (English, 299 MB) from
  HuggingFace, pinned to a fixed revision and checked file by file against
  SHA-256 hashes. Progress is shown, and a download can be cancelled and
  resumed, even after the app is closed. Damaged files are flagged and can
  be downloaded again. "Check files" re-verifies an installed model, and
  the model can be removed.
- Licenses screen and `NOTICE.md` list the Distil-Whisper and OpenAI Whisper
  weights (MIT). The ethics review is `docs/model-reviews/distil-small-en.md`.
- Speech settings: how long a pause ends a sentence (0.3–1.5 s), patient
  mode (keep listening through pauses, deliver everything at the end), and
  keeping the model loaded between sessions.
- About screen with the app version, a bug-report link and a GitHub Sponsors
  link.
- Open-source licenses screen listing every component in the APK, with the
  full license texts bundled.
- In-app privacy policy, rendered from `PRIVACY.md`.
- `fdroid` and `play` build flavors, reproducible-build settings and a
  dependency lockfile.
- One APK per ABI, and compressed native libraries in the fdroid flavor. The
  unsigned arm64 release APK drops from 58.9 MB to 15.5 MB (fdroid) or
  35.8 MB (play). The Play bundle stays at 40.2 MB.
- Backup is turned off. The app asks for two permissions: `INTERNET`, used
  only to download speech models, and the microphone, which feeds the
  on-device recognizer only.
- Native speech runtime: sherpa-onnx v1.13.8 built from source with TTS off
  (no espeak-ng or piper, so no GPL code), linked against ONNX Runtime 1.28.0
  from Maven. A build check fails if any packaged native library contains
  espeak or piper code.
- Silero VAD (v4, MIT) bundled in the app for voice-activity detection.
- `:textproc`, a pure-Kotlin module for rule-based transcript cleanup:
  - a hallucination filter
  - filler-word removal
  - spoken commands ("new line", "new paragraph", "scratch that")
  - optional spoken punctuation
  - a replacement dictionary
  - snippets
  - spacing and capitalisation when utterances are joined

  It runs on-device, with no network and no model. The rule reference is in
  `textproc/README.md`.
