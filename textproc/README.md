# :textproc — transcript cleanup rules

Pure-Kotlin JVM module that cleans raw speech-recognition output with fixed
rules. It runs fully on the device, with no network and no model
(ARCHITECTURE.md D7). It has no Android dependencies.

## Using it

```kotlin
val pipeline = TextPipeline(TextProcConfig(replacements = listOf(Replacement("kubernetes", "Kubernetes"))))

// For each final utterance:
val edit = pipeline.process(utterance, before = textBeforeCursor, nearSilent = segmentWasQuiet, silent = segmentWasSilent)
// Input method:   deleteSurroundingText(edit.deleteBefore, 0); commitText(edit.insert, 1)
// Own buffer:     transcript = edit.applyTo(transcript)
```

- Build one `TextPipeline` per config and reuse it. Construction compiles the
  rules; `process` is cheap and thread-safe.
- `before` is the text already before the cursor. It is used for spacing,
  capitalisation and "scratch that". Pass `""` when there is none (for
  example a one-shot `RecognizerIntent` result).
- `dictated` is how many characters at the end of `before` were dictated
  (#164). "Scratch that" never removes anything before them. The default,
  0, protects all of `before`. A caller starts at 0 and carries it on from
  utterance to utterance, and from one listening session to the next while
  the text stays as dictation left it, with `edit.dictatedAfter(dictated)`.
- `nearSilent` is the engine's judgement that the utterance's audio was
  near-silent (low RMS or low VAD speech probability), and `silent` that it
  was quieter still: digital silence or the mic floor, far below any soft
  speech (the app uses −50 and −58 dBFS). The module can't tell this from
  text, so it doesn't guess.
- `TextProcConfig.recognizer` says which recogniser family wrote the text
  (Whisper, Qwen3, Canary or another): each has its own phantom phrases
  (rule 2). The default, `ANY`, checks them all.
- Live partials go through `pipeline.cleanPartial(partial)` instead. It runs
  only rule 1 and, unless the hallucination filter is off, rule 2's sound-tag
  removal and loop cut, so a decoder loop or "(buzzing)" doesn't flash on
  screen before the Final replaces it. It returns `""` when nothing is left.
  The stricter end-of-partial cut (`Phantoms.cutTailRepeats`, #28) runs in
  the engine's `PartialStabilizer` instead, before words become stable.
- With `removeTrailingPeriod` (rule 10), keep each edit's `edit.held` with
  the text and pass it back as `held` with the next utterance, so the stop
  goes back when more text follows.
- All config types are plain data classes and an enum, so they serialise
  simply.

Speed on the dev machine (i7-8750H, JVM, warmed up), for a 150-character utterance with
numbers in it: about 75 µs with the default config, 100 µs with 50
replacements, 240 µs with 500. Number conversion is about 25 µs of that.
Big dictionaries cost more because every rule is part of one regex.

## Languages

`TextProcConfig.language` is the language being dictated (an ISO 639 code
or BCP-47 tag; the app passes the engine's language, see ARCHITECTURE.md).
The filler words (rule 5), numbers as digits (rule 7) and spoken commands
and punctuation (rule 8) are English. They run only when the language is
English ("en", "en-GB", …, the default), because in other languages they
damage text: the filler "er" is German for "he", "ah" is a Spanish word.
For any other language, or "" (unknown), they are skipped. When the engine
may also write other languages the user speaks (`otherLanguages`), the
fillers, number words and punctuation words that are words in one of them
are kept (rules 5, 7 and 8). Numbers as
digits also has Turkish rules ("tr", #181, see rule 7). Everything else
runs in every language, apart from the Japanese rules below. Capitals
(rules 4 and 9) follow Turkish and Azerbaijani spelling for "tr" and "az":
i → İ (#182), and there a trigger or dictionary entry matches by the same
spelling: "imzam" matches "İmzam" and "ışık" "Işık", but "sınır" not "sinir"
(#299; a plain I counts as either, for "WIFI" and "LinkedIn"). Scripts with no capitals keep their letters, Georgian too (its
Mkhedruli letters title-case to themselves, #184).

French keeps its space before `!`, `?`, `;` and `:` ("Et après ?"); rule 6
removes it in every other language.

Japanese ("ja") gets two rules of its own (#60), in rule 6: the space
removal and 「。」 at the end. They run only on an utterance with a kana or
kanji in it: on a Japanese phone, Ultra (which takes no hint) or Whisper on
Auto may hear English, and that stays plain English. Parakeet ja's output
also gets acronyms in capitals (rule 4, `lowerCaseLatin`). In every
language, no joining space goes between two Chinese or Japanese characters,
and an utterance with one in it gets no sentence capital (rule 9). The app
drops the 「うん」 Parakeet ja writes for noise before speech (`FinishedUtterances`).

**Whole words without spaces** (#62). Snippet triggers and dictionary
entries match whole words, and what counts as a word edge depends on the
script of the trigger's first and last character, in any language:

- A change of script is always an edge, so a Latin trigger next to kana,
  kanji or Hangul is a whole word: "gh" matches in 「ghのページ」 and "gh에서",
  but still not in "ghost" or 「ghostのページ」. Full-width digits and Latin
  letters (「２」, 「ｇｈ」) count as Latin here, not as Japanese: "gh" doesn't
  match in 「gh２のページ」, and a trigger "ｇｈ" matches in 「ｇｈのページ」 but
  not in 「ｇｈｏｓｔ」.
- Kanji, hiragana and Chinese match anywhere: the text has no spaces and
  no way to tell words apart without a dictionary. 「東京」 matches in
  「私は東京に」 and also in 「東京都」.
- A run of katakana is one word (a loanword), so a katakana trigger never
  matches inside one: 「メール」 matches in 「連絡先はメールです」 but not in
  「メールアドレス」 or 「ボイスメール」. A Latin letter before it is a script
  change: 「Eメール」 matches.
- Korean separates words with spaces, but particles join the end of a
  word. A Hangul trigger needs a word start, and a word end after any run of
  these particles and endings (`Words.KOREAN_PARTICLES`): 이, 가, 을, 를, 은,
  는, 의, 에, 에서, 에게, 께, 한테, 께서, 으로, 로, 와, 과, 랑, 이랑, 하고, 도, 만,
  까지, 부터, 처럼, 보다, 이나, 나, 요, 이다, 이에요, 예요, 입니다, 이야, 야.
  「메일」 matches in 「메일을」, 「메일에서는」 and 「메일이에요」, but not in
  「이메일」 or 「메일함」, and 「내 주소」 not in 「내 주소록」.

## Rule reference

This section is the source for the settings screen's help text. The rules
run in this order.

### 1. Clean-up of the raw text (always)

Unicode is normalised to NFC, so an accent typed or produced two ways
matches the same rule. Tabs, line breaks and repeated spaces become single
spaces. Invisible control characters are removed. The literal token
`<unk>` is removed: Parakeet ja writes it for a character outside its
vocabulary ("骨<unk>う品" becomes "骨う品"), in live text too. Between two
letters of a script that spaces its words it becomes a space: there Parakeet
Ultra wrote it for a quote or dash that took the space with it
("означає<unk>цивільний<unk>," becomes "означає цивільний,", #105). For Qwen3
and Canary (and `ANY`), the text is cut at a leaked `<|endoftext|>` or
`<|im_end|>` and any other `<|…|>` token is removed: Qwen3 sometimes goes on
past its end token ("system<|endoftext|>#" becomes "system", #57), and
sherpa-onnx writes out any Canary prompt token the model emits
("<|startofcontext|>", "<|el|>", #105).

With `foldIndicScripts` (#184; the app sets it for Omnilingual ASR, which
takes no language), text in another Indic script is moved into the script
of the language being dictated, when that is one of them (Hindi, Marathi,
Nepali, Sanskrit, Bengali, Assamese, Punjabi, Gujarati, Oriya, Tamil,
Telugu, Kannada, Malayalam), in live text too. The nine Indic scripts sit
in parallel Unicode blocks (U+0900–U+0D7F), so each letter keeps its place
in the block: on a Gujarati setting "सर्व प्रतम" becomes "સર્વ પ્રતમ", on a
Telugu one Kannada "ಎಂತ" becomes "ఎంత". A run of one script's letters
moves only as a whole, when every letter in it has a counterpart: Tamil has
no kha, so a Devanagari "खाना" stays as it is rather than become half Tamil.
Only the offsets the scripts share move (signs, vowels, consonants, vowel
signs, virama, om, digits): each script's own letters and signs (Bengali's
khanda ta, Telugu's tsa, Malayalam's chillus, the tippi, currency,
fractions) keep their word where it is, and Malayalam's 0x3C (its virama,
the others' nukta) moves neither way. Joiners (ZWNJ, ZWJ) stay inside the
word. Assamese gets its own ra and wa (ৰ ৱ). A changed text is put back into
NFC (Devanagari श becomes Gurmukhi ਸ + ਼). The dandas (। ॥), which every
Indic script uses, and every other script stay as they are. The language
is the cleanup language: on Auto with a language outside this list (an
English phone, say), nothing is folded.

### 2. Hallucination filter

Whisper sometimes "hears" a stock phrase in silence or noise, such as
"Thank you." or "Thanks for watching!", and in Japanese
「ご視聴ありがとうございました」. `phantomFilter` has three values.
The app always uses **Only when quiet** and has no setting for it (#42);
the others are for other callers and tests:

| Setting | Behaviour |
|---|---|
| **Only when quiet** (default) | Drops the utterance when the text is nothing but stock phrases **and** the audio was quiet enough for them (the two tiers below). If you really say "thank you", it stays. |
| **Always** | Drops utterances made only of stock phrases, whatever the audio was. |
| **Off** | Keeps everything. |

Each recogniser has its own stock phrases (`TextProcConfig.recognizer`,
#57): Whisper's, Qwen3's and Canary's, measured on noise with every
language picked (`docs/benchmarks/2026-10-phantoms.md` has the tables; each
phrase in `Phantoms.kt` says how often each model wrote it). Whisper's
phrases are never checked against Qwen3's text, and so on; Parakeet,
Nemotron and Granite have none. The whole utterance must consist of them
("Thank you. Bye."): "Thank you for the help." is never dropped. Case,
punctuation (full-width too) and the number in a phrase don't matter
("Untertitelung des ZDF, 2017"), Turkish dotted and dotless i count as
"i" ("ALTYAZI M.K."), and sentences split at 「。」 too.

There are two tiers, because the rule is never to silently delete
something a user might really say:

- **Distinctive** phrases nobody dictates as a whole message go when the
  audio was near-silent (`nearSilent`), in every language: subtitle
  credits and outros ("Untertitelung des ZDF, 2020", "Продолжение
  следует...", 「ご視聴ありがとうございました」, "다음 영상에서 만나요."),
  "thanks for watching" and "please subscribe" in English, Qwen3's
  "system" in each language, Canary's "T S F". Every language, because the
  text shows its own language: Whisper on Auto may write Japanese for
  noise on an English phone.
- **Ordinary** words and sentences a user may say on their own go only
  when the audio was silent (`silent`), and only in their own language:
  "Vielen Dank." in German, "Gracias." in Spanish, "E aí" in Portuguese,
  「我」 and 「你」 in Chinese. Whisper's English ones (thank you, thank you
  very much, thank you so much, thanks, subscribe, bye, bye bye, goodbye,
  you, okay, so) count in every language, because on Auto Whisper writes
  English for noise whatever the phone's language. A soft "Gracias" at
  −55 dBFS stays; the same word from the mic floor goes.

Yes/no answers and fillers (「はい」, "sí", "ja", 「嗯」) are on neither list,
so a quiet one-word reply always stays.

The app also holds some phrases back when they are a session's first
text, at any level, and drops them when speech follows
(`Phantoms.isPreSpeechPhantom`; ARCHITECTURE.md): Whisper's distinctive
ones and 「おわり」, Qwen3's 「システム」. They are what those engines write
for the breath before the first Japanese word.

Unless the filter is off, sound tags are always removed, wherever they are
in the utterance:

- tags in square brackets, such as `[BLANK_AUDIO]` and `[Music]`
- ♪ notes
- lone opening brackets, such as the `( ( ( (` Whisper writes for mains hum
- noise captions in round brackets or asterisks: all capitals (`(MUSIC)`,
  `(APPLAUSE)`), or up to four words that name a sound (`(buzzing)`,
  `(laughs)`, `(wind howling)`, `(soft music playing)`, `*coughs*`). A
  caption needs at least one sound word ("buzzing", "laughs", "music",
  "coughing", "static" and about 100 more), and its other words must be
  from a short list of sound sources and fillers ("dog", "wind",
  "background", "the").

Any other round-bracket group is kept, because real speech has
parentheticals: "(after five)", "(page 4)" and "(the music was loud)" stay.
Such a group is removed only when the utterance is nothing but bracketed
groups. Any other asterisk group stays even alone ("*important*"): Whisper
writes "* Musik *" and "*Klopfen*" for noise in German and "*cris*" in
French (#57), and those name a sound.

Unless the filter is off, **decoder loops** are cut too. Canary sometimes
gets stuck repeating a letter or word until its length limit ("E E E E
…", "S E S E …", about one utterance in 200), and Whisper and Nemotron
occasionally do the same ("the the the …", "Get Get Get …"). A word,
letter or block of up to three of them repeated 6 or more times in a row,
ignoring case and punctuation, counts as a loop; real speech in the
benchmark sets never repeats a word more than 4 times.

- A loop that runs to the end of the utterance is removed from its first
  word: "E E E … E" inserts nothing, "It was the T T T … T" inserts "It
  was the".
- A loop followed by more words is a stutter the recogniser recovered
  from, so one copy stays: "No the the the … the scrolling" becomes "No
  the scrolling". Single letters are not kept: "T T T … T Looks a bit
  like" becomes "Looks a bit like". That is for alphabets: a Korean
  syllable, a Chinese character or a Hindi letter is a word and keeps one
  copy ("네 네 네 네 네 네 알겠습니다" becomes "네 알겠습니다"). Vowel signs and
  tone marks count when words are compared, so "का की के" is no repeat (#299).
- A loop the recogniser's length limit cut off mid-word ("Uh, Uh, U")
  still counts as running to the end.
- Up to 5 repeats are left alone ("no no no no no"), and digits never
  count: "five five five five five five zero one four two" is a phone
  number. Nor do the words for digits in most of the languages the engines
  write, so "cinco cinco cinco" stays in the live text too (#311). A few are
  left out because they are also fillers or small words that do loop ("um",
  "un", "en", "to", Hindi "दो").
- Loops with no spaces are cut inside a word, or inside a whole Chinese,
  Japanese or Thai sentence. A unit of 2 to 10 letters repeated 6 or more
  times back to back, alone or joined by `. , - /` or `，、`, keeps one copy, and
  the debris of the same letters after it goes too: Whisper's "It's an
  xlsx.xlsx.xlsx.….xxlsx.xx.xxxx" inserts "It's an xlsx". A run of 10 or
  more of one letter goes whole ("港神อออ…อ出道" inserts "港神出道"),
  unless it stretches a word in the same script, which keeps one letter
  ("Nooooooooooo" inserts "No"). Digits, punctuation and the Japanese
  long-vowel mark "ー" never count; "hahaha", "bye-bye", "哈哈哈哈" and
  "ㅋㅋㅋㅋ" stay.
- The live text shown while you speak (with the engines that re-read the
  utterance: Whisper, Parakeet, Canary) is stricter at its end: 3 repeats
  there keep one copy ("a test test test" shows "a test"), because a
  recogniser that hears a half-finished word often repeats it. The
  finished text still uses the 6-repeat rule.

### 3. Snippets

Say a trigger phrase and it is replaced by your saved text, exactly as
written, including line breaks. Triggers match whole words in any case:
"my email" matches "My email" but not "my emailing". In Chinese and
Japanese a trigger also matches inside a sentence (see Languages).

- No later rule changes the saved text. Fillers, commands and
  capitalisation all leave it alone.
- If you say the trigger on its own, only the saved text is inserted.
  Whisper's full stop after it is dropped.
- Inside a sentence, the punctuation around the trigger is kept, except
  that a saved text ending in `.` `!` `?` (or 。！？) doesn't get the
  recogniser's mark after it too (#214): with `signature -> Best regards.`,
  "Signature. Thanks." gives "Best regards. Thanks.", not
  "Best regards.. Thanks.", and before a line break "Best regards.⏎".
- **A snippet that is only a line break** (#99) works like the "new line"
  command (two or more line breaks: "new paragraph"), in every language and
  with the spoken commands off. The space before it and the punctuation the
  recogniser put right after the trigger are dropped, and the next sentence
  starts with a capital: with `à la ligne -> ⏎`, "Bonjour. À la ligne. Le
  monde." gives "Bonjour⏎Le monde." (the period before it goes too, see
  rule 8). The spoken commands are English only, so this is how other
  languages get a line break (the app's Snippets editor saves a text that
  is only a line break, and lists it as "Line break"). The replacement
  dictionary can't insert one: its editor and text format are one line per
  rule, and the tidy-up after it turns line breaks into spaces.

### 4. Replacement dictionary

Each rule is `wrong -> right`. It fixes a word or phrase the recogniser
keeps getting wrong.

- Matches whole words in any case. "teh" matches "Teh" but not "tehran".
  A possessive still matches: "github's" matches "github". A contraction
  does not: "don" doesn't match "don't". In Chinese and Japanese an entry
  also matches inside a sentence (see Languages).
- Spaces in the left side match any spacing: `git hub -> GitHub`.
- **Capitalisation:** if the right side contains a capital letter, it is
  used exactly as written (`kubernetes -> Kubernetes`). Otherwise it follows
  what was heard: "teh" → "the", "Teh" → "The", "TEH" → "THE".
- **Overlapping rules:** the longest match wins. With `new york -> New York City`
  and `york -> Yorkshire`, "new york" becomes "New York City" and "york" on
  its own becomes "Yorkshire".
- Rules don't chain. With `x -> y` and `y -> z`, "x" becomes "y".
- If two rules have the same left side, the first one wins.
- An empty right side deletes the phrase: `basically ->`.
- Text format for import and export (`Replacement.parseList` /
  `formatList`): one rule per line, `wrong -> right`. Lines starting with
  `#` and blank lines are ignored.

**Acronyms in capitals** (Parakeet ja only: `lowerCaseLatin`, set from the
engine). Parakeet ja's vocabulary has only lower-case Latin letters, so it
writes "fbi", "f1", "m16". In an utterance with a kana or kanji, a run of
ASCII letters and digits that starts with a letter, has at most 4 letters
and no capital becomes upper case: "fbi" → "FBI", "ジョンfケネディ" →
"ジョンFケネディ". Longer words ("safari"), runs with a capital ("iPhone",
"pH") and runs starting with a digit ("11n") stay. Engines that write case
(Whisper, Qwen3) never get this, so their "web" or a romaji "desu" stays.
It runs on the text between the dictionary's matches, so a replacement
keeps its own case ("gh -> github" gives "github", not "GITHUB").

### 5. Filler words

When this is on, "um", "umm", "ummm", "uhm", "uh", "uhh", "uhhh", "er",
"erm", "ah", "ahh", "hm", "hmm" and "hmmm" are removed, along with the
commas Whisper puts around them:

- "So, um, I think" → "So I think"
- "Yes, um I agree" → "Yes, I agree"
- "Um, it works." → "It works." (the next word gets the capital)
- "I went there. Um. And then" → "I went there. And then" (its own full stop goes too)

Real words are kept:

- the filler inside a longer word ("umbrella", "summer")
- a hyphenated word ("uh-oh")
- all capitals ("ER")
- similar real words ("err")
- "mm", which means millimetres, is not in the list

With English first and another language beside it (`otherLanguages`, #319),
a filler that is a word there stays, in English text too: "er" and "um" with
German, "er" with Danish, Dutch or Swedish, "um" with Portuguese, "ah" with
French ("Ah bon ?"). `Fillers.kt` has the whole table. The other fillers,
such as "uh" and "hmm", still go.

The list is English and is used only for English (see Languages). It can
be replaced in the config (`fillerWords`).
Words like "like" or "you know" are not removed by default, because they are
often meant.

### 6. Punctuation and spacing tidy-up (always)

Removing words can leave stray punctuation, so these are fixed:

- a space before `, . ! ? ; :` is removed ("Hello , world" → "Hello, world"),
  but ".NET" keeps its dot. In French only the space before `, .` and `…`
  goes.
- a comma right before a full stop is removed, but not before a word that
  starts with one ("C#, .NET", ".env, .gitignore")
- punctuation left at the start of an utterance is removed
- a space after a full-width mark (，、。！？；：) before a Chinese or Japanese
  character is removed, in any language: 「你好， 世界」 → 「你好，世界」 (X-ASR
  writes a space after every comma, #206). One before Latin letters stays, as
  between two utterances (rule 9).

An utterance left with only punctuation inserts nothing.

In Japanese only, for an utterance with a kana or kanji in it:

- a single space between two Chinese or Japanese characters is removed
  (「静かに まを開けた」 → 「静かにまを開けた」); one next to Latin letters stays
- **Sentence end.** A finished utterance that ends in a letter or digit gets
  「。」. The Japanese models end only some utterances with a mark, and each
  utterance ends at a pause, so it is mostly a sentence. It raised Parakeet
  ja's punctuation F1 from 26 to 56 on FLEURS-ja and Whisper turbo's from 62
  to 74. Nothing is added after any mark or bracket (。、？！」）…), after a
  snippet, or to live text. Parakeet ja has no 「？」, so a question gets 「。」
  too (「明日来ますか。」), which is normal in formal Japanese.

### 7. Numbers as digits

When this is on (the default), numbers spoken as words become digits. It
matters for engines that write words: Nemotron, Canary and Qwen3 write
"twenty five percent", Whisper and Parakeet mostly write "25%" already. On
the #14 dictation set it cut Canary's raw word error rate from 57 % to 32 %
and Nemotron's from about 70 % to about 50 %
(`docs/benchmarks/2026-09-host-wer.md`). English only: it doesn't run for
other languages (see Languages), apart from Turkish (below).

| Heard | Written |
|---|---|
| twenty five, two hundred and forty nine, twelve thousand three hundred | 25, 249, 12,300 |
| one million downloads, two point five billion | 1 million downloads, 2.5 billion |
| twelve point five percent, one point thirteen point eight | 12.5%, 1.13.8 |
| forty nine dollars and ninety nine cents, eighteen hundred dollars, thirty five euros | $49.99, $1,800, €35 |
| nine thirty AM, at six forty five, four fifteen p.m. | 9:30 AM, at 6:45, 4:15 p.m. |
| twenty twenty six, nineteen oh five | 2026, 1905 |
| March fourteenth, twenty twenty seven; the second of October | March 14th, 2027; the 2nd of October |
| the fifteenth, twenty first century | the 15th, 21st century |
| four eight two one three, four oh four | 48213, 404 |
| minus four degrees, gate B twenty two, v two | -4 degrees, gate B22, v2 |

**Small numbers stay words.** Zero to nine and first to ninth are left as
words ("three boxes", "the first time", "one of them", "at one point"),
as most style guides write them. They become digits only when something
next to them makes them a quantity:

- a unit after them: percent, degrees, a currency, metric and imperial
  units, cups and spoons, bytes, volts ("two cups" → "2 cups"). Time spans
  are not units: "three weeks" stays.
- a time: "seven PM", "five o'clock", "seven in the evening". "One" before
  "in the morning" or "at night" needs a word before it that says it is the
  hour ("at one in the morning", "it was one at night"), because it is as
  often a pronoun: "no one in the morning", "the one at night" and "take one in
  the morning" stay (#299).
- a month: "June third" → "June 3rd", "the second of October"
- a label word before them: page, chapter, step, room, gate, version,
  level, floor, flight, exit, Android and a few more ("page 7")
- "minus", or a single letter before them ("B2")
- a decimal point: "two point five" → "2.5"

"A couple", "a hundred", "hundreds", "a dozen" and "half" are never
converted. Numbers from ten up always are.

**"A hundred and …"** With a further number, "a hundred", "a thousand" and
so on are one amount: "a hundred and fifty dollars" → "$150", "a thousand
two hundred" → "1200". The "a" stays where it belongs to the next word ("a
hundred and fifty dollar fine" → "a $150 fine"). These stay as said:

- "a thousand and one nights", "a hundred and one reasons" (an idiom), and a
  small number without "and" ("a hundred two year olds"), unless a unit or
  currency follows ("a hundred and one dollars" → "$101")
- "a hundred and three quarters", "a million and a half"
- "a hundred twenty dollar bills": it may be $120 or a hundred of $20

**Pairs.** Two numbers said back to back are read the way people say
them:

- an hour and minutes (1–12, then 10–59 or "oh" plus a digit) become a time
  when "am", "pm", "o'clock", "in the morning" or "at night" follows, or
  "at", "by", "from", "until" or "around" comes before. Ten, eleven and
  twelve become a time even without that ("ten thirty" → "10:30"). A unit,
  currency or percent after the pair makes it a number instead ("at three
  fifty degrees" → "at 350 degrees").
- otherwise two two-digit numbers make a year or a four-digit number
  ("nineteen fifty dollars" → "$1,950"), and a digit plus a two-digit
  number makes a house or room number ("seven forty two" → "742").
- a range stays words (#299): two numbers side by side, the second larger
  but not by much, with something counted after them: a time span, "people",
  "times", a unit, a currency or percent ("five ten minutes", "twenty thirty
  people", "ten twenty percent", and "twenty thirty second clips", where
  "thirty second" is no ordinal, #311). "Three sixty five days", "one fifty pounds"
  and "nineteen fifty dollars" are still one number. After "at", "by", "from",
  "until" or "since", a pair before "people", "times" or "hours" is still a time
  or a year ("at ten fifteen people arrived"), and after "in" one before
  "people" or "times" is a year.
- "fifty fifty" and "twenty four seven" stay words, except after a label word
  ("room fifty fifty" → "room 5050").
- three or more single digits make one digit string ("nine one one" →
  "911"). Commas stop that: "one, two, three" stays.

**Digits already there** are left alone, apart from three fix-ups:
"9.30am" → "9:30am", "$1800" → "$1,800", and "to$5" → "to $5". Running the
rules on their own output changes nothing.

**Phone numbers.** A digit run gets US phone punctuation when the same
sentence says it is a phone number: "phone", "call", "text", "cell",
"mobile", "fax", "dial" or "voicemail" up to eight words before it (or
four after), or "number" after "my", "your", "cell", "home" and the like.

| Heard | Written |
|---|---|
| my phone number is five five five zero one four two | my phone number is 555-0142 |
| call me at five five five, five five five, zero one four two | call me at 555-555-0142 |
| call one five five five five five five zero one four two | call 1-555-555-0142 |
| my number is plus four four two zero seven nine four six zero one two three | my number is +442079460123 |
| call plus one five five five five five five zero one four two | call +1 555-555-0142 |

- Seven digits become `555-0142`, ten `555-555-0142`, eleven starting with
  1 `1-555-555-0142`. After "plus" or "+", 8 to 15 digits are written
  `+` and the digits with no grouping (the international E.164 form),
  except `+1` numbers, which get the US grouping.
- Groups the recogniser split are joined when their shape fits: "555 0142",
  "555, 0142", "1 555 555 0142".
- Without the context the digits stay as they are: "Order number
  5550142", "the number is 5550142", "Invoice 5555550142". A sentence end
  between the context word and the digits blocks it, and so does a
  quantity word after them ("5550142 dollars").
- Digits that already have punctuation ("555-0142") are left alone.

**Commas** go into numbers of 10,000 and up and into money from $1,000 up.
Years, digit strings and plain four-digit numbers get none.

Limitations:

- A snippet's text and a dictionary rule's left side see the words, not
  the digits, because they run first. `catch twenty two -> Catch-22`
  works.
- "Wait a second" and "the fifth" stay words, and so does "twenty second"
  unless a month is next to it, because it is as often a duration.
- Fractions stay words: "half a teaspoon", "three quarters", "one hundredth of
  a second", "a tenth of the price", "one tenth the size" (#299).
- "may" and "march" count as months only with a capital letter.
- A digit before a two-digit number is read as one number: "two twenty
  dollar bills" becomes "$220 bills". With the hyphen ("two twenty-dollar
  bills") it stays as it is.

**Other languages beside English** (`otherLanguages`, #320). A number word
that is also a word in one of the user's other languages stays a word unless
it is clearly a number: "ten" with Polish, Czech, Slovak ("this"), Dutch or
Spanish, "eleven" with Swedish, Danish or Norwegian ("the pupil"), "six" with
French. `Itn.kt` has the whole table. It is clearly a number inside a longer
one ("ten thousand", "ten thirty", "ten point five"), after a label word or a
month ("page ten"), or before a unit, a currency, a time, a time span or
people ("ten dollars", "ten pm", "ten minutes"). A neighbour that could stand
there in the other language doesn't count ("ten kilogram" is Polish too). So
"I saw ten of them" stays as said with Polish ticked.

Turn it off in Settings → Text cleanup → Write numbers as digits
(`numbersAsDigits`).

**Turkish** (`TurkishItn`, #181). For the Turkish streaming Zipformer, which
writes every number as words. The same switch turns it off.

| Heard | Written |
|---|---|
| on gün, yirmi üç, iki bin yirmi altı, yüz bin | 10 gün, 23, 2026, 100.000 |
| bin sekiz yüzlerden, yetmişten fazla, yirmili yaşlarda | 1800'lerden, 70'ten fazla, 20'li yaşlarda |
| yirmi birinci yüzyıl, onuncu | 21'inci yüzyıl, 10'uncu |
| yüzde on, yüzde elli beşi, yüzde üç virgül beş | %10, %55'i, %3,5 |
| üç virgül beş, altı nokta beş, iki buçuk milyon | 3,5, 6.5, 2,5 milyon |
| bir milyon, üç yüz milyon kişi | 1 milyon, 300 milyon kişi |
| saat dokuz otuz, gece on bir otuz beşte, saat üç buçukta | saat 9:30, gece 11:35'te, saat 3:30'da |
| beş kilometre, üç mayıs, sayfa yedi, eksi beş derece | 5 kilometre, 3 mayıs, sayfa 7, -5 derece |

- **A suffix stays, after an apostrophe**, as Turkish writes it after
  digits. Ordinals keep theirs too ("21'inci", not "21.": a period would
  read as the end of a sentence).
- **Small numbers stay words**, as in English: one-word numbers below ten,
  and "yüz" or "bin" alone, become digits only with a unit, a month,
  "yüzde", "eksi", "virgül" or "nokta" next to them, or a label word before
  them (sayfa, bölüm, madde, sürüm, kapı, oda, saat, …). So "iki kişi",
  "üç gün" and "beş katı" stay, and so do "yedi" (also "ate"), "altı" (also
  "underneath"), "yüz" (also "face" and "swim") and "bin" (also "get on").
  After a label word other than "saat", a suffixed word is a pronoun and
  "altı" is "under": "oda onun", "kapı birine", "sayfa altı" stay.
- **A lone "yüz" or "bin" starts no compound with "bir" or a suffixed
  "on-"**: "otobüse bin ona söyle", "bu yüz onun", "otobüse bin bir saat"
  stay ("bin bir" for 1001 stays words too).
- **"bir" is also "a"**: it stays a word before a unit and after a label
  word too ("bir kilometre", "kapı bir anda açıldı"), and before "aralık",
  "ocak" and "ekim" ("bir aralık" is "for a while"). Another month, "yüzde",
  "eksi", "virgül" or a larger number make it a number ("1 mayıs",
  "%1", "21", "1 milyon"). A month counts with a case ending only
  ("mayısta"): "üç martı" is three seagulls.
- **A one-word number with a suffix** converts on its own only for the
  tens: "yirmide" → "20'de", "onuncu" → "10'uncu", but not "onu", "ona",
  "onlar" (pronouns). The others need context like any small number:
  "biri", "ikisi", "dördüncü", "bu yüzden" stay. Suffixes are checked for
  vowel harmony, so "iki bina" (two buildings) stays.
- **Ranges stay words**: two numbers side by side with the larger second
  ("beş on dakika", "on on beş gün", "üç beş kuruş").
- **"Each" numbers stay words**, whole, as Turkish writes them: "yirmi beşer
  lira", "beşer bin lira", "on beşerli gruplar" (#299).
- **Times** need "saat" or a part of the day (sabah, öğle, akşam, gece)
  before the hour: "altı otuz ile yedi otuz" alone stays (a range), and so
  does a span ("sabah beş on dakika").
- "on binlerce", "yüzlerce" and the like stay words.
- Thousands are grouped with a dot from 10.000 up, as Turkish writes them;
  years and smaller numbers get none. The decimal mark is a comma
  ("virgül"); "nokta" writes a dot ("802.11").
- Not handled: fractions ("üçte bir", "üç bölü iki"), scores ("altı
  altıya"), "çeyrek" times, digit-by-digit phone numbers, letters before a
  number ("f bir" for F1), a minus before a percentage ("eksi yüzde iki" →
  "eksi %2").
- **Beside English, French, Polish, Finnish and others** (#320), "on" is
  also a word there ("on the table"), so it converts only in a compound
  ("on iki") or with context: "yüzde", "saat", a unit, a month, a time span
  or people ("on gün", "on kişi"). "On kutu" then stays. The same goes for
  "elli" beside Italian or Finnish. `TurkishItn.kt` has the table.
- Tens always convert, so the rare verb "yetmiş" ("it was enough") becomes
  "70".

### 8. Spoken commands

Commands are whole phrases in any case. Any punctuation Whisper put right
after a command ("New line.") is dropped, the full-width marks Chinese and
Japanese engines write too (。、，！？；：), and so is a mark after a space
(French "à la ligne !"). A command followed by an
apostrophe is ordinary speech: "scratch that's fine" and "the new line's
colour" are left alone.

"New line" and "new paragraph" (and a line-break snippet, rule 3) also drop
the full stop the recogniser wrote right before them (#99): "Hello. New
line. World." gives "Hello⏎World.", as Apple's dictation does. The
recogniser writes it because you paused before the command. Kept: a `?`
or `!`, an ellipsis, a comma ("Dear John,⏎"), a period said aloud
("period new line", with spoken punctuation on), the period that ends a
snippet's text ("Best regards."), an abbreviation of two or more single
letters ("9 a.m.", "the U.S.", "e.g."), the 。 of Chinese and Japanese,
and a period that was already in the field before this utterance, which
may be one you typed. So a pause long enough to end the utterance before
"new line" keeps the period. "etc." and "Dr." before "new line" lose
their period, as does "Plan B.".

| Say | Result |
|---|---|
| "new line", "newline", "next line" | a line break |
| "new paragraph", "next paragraph" | a blank line (never more than one) |
| "scratch that" | removes the last sentence (see below) |

**"Scratch that", exactly:**

1. If the text ends with a line break, it removes the line break(s) only.
2. Otherwise it removes the last sentence. That is everything after the
   last `.`, `!` or `?` followed by a space, or after the last line break.
3. If there is no such point, it removes all of the dictated text.

It reaches back only into dictated text (#164, `dictated`): earlier
utterances, of this listening session or the ones before it, but never text
that was typed or was there already, nor a space or line break typed before
the dictated text. Say it twice to remove two sentences.

Limitations:

- "Dr. Smith" counts as a sentence end.
- The phrase also fires inside normal speech ("scratch that itch").

Commands can be turned off (`spokenCommands`). Commands and spoken
punctuation are English and run only for English (see Languages).

**Spoken punctuation** is off by default (`spokenPunctuation`), because
these are also normal words ("the trial period"). `:textproc` treats the two
switches separately; the app's Settings puts punctuation ("Punctuation
words") under Voice commands and applies it only while commands are on
(#42).

| Say | Result |
|---|---|
| "period", "full stop" | `.` |
| "comma" | `,` |
| "question mark" | `?` |
| "exclamation mark", "exclamation point" | `!` |
| "colon" | `:` |
| "semicolon" | `;` |

With other languages beside English (`otherLanguages`, #320), a mark whose
name is a word in one of them stays a word: "colon" with Spanish, French,
Italian, Catalan, Romanian or Welsh, "period" with Swedish, Croatian,
Serbian, Bosnian or Slovenian ("full stop" still works). "Comma" is always a
mark: the Italian word (a paragraph of a law) is rare.

What you say wins over Whisper's own punctuation next to it. "I'm done,
period." gives "I'm done."

### 9. Joining and capitalisation

Each utterance is joined to the text before the cursor:

- **Spacing:** a single space is added between words. No space is added
  after a line break or an opening bracket, or before closing punctuation
  (`, . ! ? ; : … ) ] } ’ ”` and `%`). An existing trailing space isn't
  doubled. No space is added between two Chinese or Japanese characters
  (Han, kana, 「。、」 and full-width marks such as 「？」), in any language:
  「です。」 + 「明日も」 gives 「です。明日も」. A switch of script keeps it:
  「東京」 + "and it was great" gives 「東京 and it was great」. Korean keeps
  its space.
- **Capitalisation** (`capitalizeSentences`, on by default): the first letter
  is capitalised at the start of the text, after a line break, and after
  `.`, `!`, `?`, `。`, `！` or `？`. It is not capitalised after an ellipsis ("…" or "...").
  Turkish and Azerbaijani ("tr", "az") capitalise by their own spelling, "iki"
  → "İki" and "ılık" → "Ilık" (#182); every other language "iki" → "Iki".
  A digit or a snippet at the start is left alone. Nothing is ever
  lowercased, so a mid-sentence join keeps Whisper's capital ("I went to
  the" + "Store." stays "Store"), because proper nouns can't be told apart.
  Not in an utterance with a Chinese or Japanese character in it: those
  scripts have no capitals, so a Latin word there keeps its own case
  ("npm。", "iPhoneを買った。").

### 10. Remove trailing period (`removeTrailingPeriod`, off by default)

For chat messages (#249, GitHub #34): the full stop at the very end of the
text comes off, in any language. "Hello. I'll be there soon." gives "Hello.
I'll be there soon"; "How are you?" stays.

- **Only the last stop.** Dictation arrives one utterance at a time, so the
  stop each Final loses is handed back as `TextEdit.held` (a `HeldStop`).
  Pass it to the next `process` call for the same text (`held = …`): when
  the text still ends as that edit left it, the stop goes back first and the
  next utterance joins on as it would with the switch off ("Hello" + "I'll be
  there soon." → "Hello. I'll be there soon"). The text is then always the
  switch-off text less its own final stop: a "new line" keeps the restored
  stop, as it would have kept it ("Hello." + "New line." + "World." →
  "Hello.⏎World"). Text that changed in between (typed after, cleared,
  another field) doesn't get it back; spaces typed after it are fine, and
  the stop goes back before them ("Hello" + " " + "how are you?" → "Hello.
  How are you?"). A typed line break is not: putting the stop back would
  delete it and write it again, which rich web editors mishandle (#228), so
  "Hello" + Enter + "World." gives "Hello⏎World". A short text must match whole, a longer one its last 64
  characters. An utterance that adds nothing (empty, fillers alone, a
  "scratch that" back to where it began) leaves the text as it is and passes
  the held stop on.
- **Which stop:** each script's sentence-final full stop: `.` `。` `।` `။`
  `።` `۔` `។` `։` `．` (Latin and most scripts, Chinese and Japanese,
  Devanagari and the other Indic scripts, Myanmar, Ethiopic, Urdu, Khmer,
  Armenian, the full-width stop). Japanese loses the 「。」 rule 6 adds too. A
  closing quote or bracket after it stays: '"Hello."' → '"Hello"'.
- **Kept:** `?`, `!`, an ellipsis (`...`, `…`, 「。。。」), an abbreviation of
  single letters ("U.S.", "a.m.") or a common one ("etc.", "vs.", "Ph.D.",
  and titles and company words by case: "Dr.", "Inc." keep their dot, "20
  ms." and "She has MS." don't; "No." and "Co." are ordinary words), a
  "period" said aloud with Punctuation words, the end of a snippet's text,
  and a stop that was already in the text before this utterance (one the
  user may have typed, or said as "period" earlier). The exception is a stop
  the cleanup put back (`HeldStop.restoredFromEnd`, which an utterance that
  changes nothing before it carries on): a "scratch that" back to it takes
  it off again, so "Hello." + "Goodbye." + "Scratch that." gives "Hello".
  Only the stop put back last is known; one further back stays ("A." + "B."
  + "C." + "Scratch that." twice gives "A."). Decimal points and a URL's
  dots never end the text.
- **Only at the end of the text:** `process(atEnd = false)`, when text
  follows the cursor in its paragraph (an input method writing mid-field):
  no stop comes off and none goes back, or that text would join this
  sentence with none between them.
- **Kept whatever the switch says:** `process(keepFinalStop = true)`, for a
  text that isn't a chat message (an audio file's transcript). A held stop
  still goes back.
- A live partial loses its own stop too (`partial = true`), so a keyboard
  that commits the partial as it stands writes what the Final would.
