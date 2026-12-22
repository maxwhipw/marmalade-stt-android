package app.marmalade.stt.textproc

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Table-driven tests. Each case feeds [Case.utterances] through one pipeline in
 * order, starting from [Case.before], and checks the final text.
 */
class TextPipelineTest {
    private data class Case(
        val name: String,
        val utterances: List<String>,
        val expected: String,
        val before: String = "",
        val config: TextProcConfig = TextProcConfig(),
        val nearSilent: Boolean = false,
        val silent: Boolean = false,
        val dictated: String = "",
    )

    private fun case(
        name: String,
        input: String,
        expected: String,
        before: String = "",
        config: TextProcConfig = TextProcConfig(),
        nearSilent: Boolean = false,
        silent: Boolean = false,
        dictated: String = "",
    ) = Case(name, listOf(input), expected, before, config, nearSilent, silent, dictated)

    private fun run(cases: List<Case>) {
        val failures = cases.mapNotNull { c ->
            val pipeline = TextPipeline(c.config)
            var dictated = c.dictated.length
            val actual = c.utterances.fold(c.before + c.dictated) { text, u ->
                val edit = pipeline.process(u, text, c.nearSilent, c.silent, dictated = dictated)
                dictated = edit.dictatedAfter(dictated)
                edit.applyTo(text)
            }
            if (actual == c.expected) null else "${c.name}: expected <${c.expected}> but was <$actual>"
        }
        if (failures.isNotEmpty()) fail("${failures.size} of ${cases.size} failed:\n" + failures.joinToString("\n"))
    }

    private val plain = TextProcConfig(removeFillers = false, spokenCommands = false, capitalizeSentences = false)
    private val punct = TextProcConfig(spokenPunctuation = true)

    /**
     * #57: each recogniser's phrases, in two tiers. Distinctive phrases (subtitle credits,
     * outros) go from near-silent audio in any language; ordinary ones ("Gracias.", 「我」, "Thank
     * you.") only from silent audio and only in their own language. Real speech stays.
     */
    @Test fun multilingualPhantoms() {
        val whisper = TextProcConfig(recognizer = Recognizer.WHISPER)
        fun w(language: String) = whisper.copy(language = language)
        val qwen3 = TextProcConfig(recognizer = Recognizer.QWEN3)
        val other = TextProcConfig(recognizer = Recognizer.OTHER) // Parakeet Ultra, Nemotron, …
        val canary = TextProcConfig(recognizer = Recognizer.CANARY, language = "de")
        run(listOf(
            // Distinctive, near-silent, any language.
            case("ja: turbo's phrase dropped when near-silent", "ご視聴ありがとうございました", "", config = w("ja"), nearSilent = true),
            case("ja: with a full stop", "ご視聴ありがとうございました。", "", config = w("ja"), nearSilent = true),
            case("ja: said aloud, it stays", "ご視聴ありがとうございました。", "ご視聴ありがとうございました。", config = w("ja")),
            case("ja: said aloud without a mark, it gets one", "ご視聴ありがとうございました", "ご視聴ありがとうございました。",
                config = w("ja")),
            case("ja: followed by real speech, it stays", "ご視聴ありがとうございました。明日も来ます。",
                "ご視聴ありがとうございました。明日も来ます。", config = w("ja"), nearSilent = true),
            case("ja: inside a sentence, it stays", "皆さん、ご視聴ありがとうございました。",
                "皆さん、ご視聴ありがとうございました。", config = w("ja"), nearSilent = true),
            case("en phone, Whisper on Auto writes Japanese for noise", "ご視聴ありがとうございました。", "",
                config = w("en"), nearSilent = true),
            case("en phone, Korean outro", "다음 영상에서 만나요.", "", config = w("en"), nearSilent = true),
            case("en phone, Russian credit", "Субтитры сделал DimaTorzok", "", config = w("en"), nearSilent = true),
            case("de: ZDF credit with any year", "Untertitelung des ZDF, 2017", "", config = w("de"), nearSilent = true),
            case("digits match only digits: no number", "Untertitelung des ZDF", "Untertitelung des ZDF",
                config = w("de"), nearSilent = true),
            case("digits match only digits: a word", "Untertitelung des ZDF, Teil zwei", "Untertitelung des ZDF, Teil zwei",
                config = w("de"), nearSilent = true),
            case("tr: credit in capitals, on an English phone", "ALTYAZI M.K.", "", config = w("en"), nearSilent = true),
            case("tr: dotted capital I", "İZLEDİĞİNİZ İÇİN TEŞEKKÜR EDERİM.", "", config = w("tr"), nearSilent = true),
            case("en: full-width mark", "Thanks for watching！", "", config = w("en"), nearSilent = true),
            case("en: full-width mark, then real speech", "Thanks for watching！See you at five.",
                "Thanks for watching！See you at five.", config = w("en"), nearSilent = true),
            case("en: full-width question kept", "Really？", "Really？", config = w("en"), silent = true),
            // Ordinary: silent audio only (digital silence, the mic floor), own language only.
            case("es: a quiet Gracias (-55 dBFS: near-silent, not silent) stays", "Gracias.", "Gracias.",
                config = w("es"), nearSilent = true),
            case("es: Gracias from silence goes", "Gracias.", "", config = w("es"), silent = true),
            case("es: Gracias said aloud stays", "Gracias.", "Gracias.", config = w("es")),
            case("en: a quiet Thank you stays", "Thank you.", "Thank you.", config = w("en"), nearSilent = true),
            case("de: English Thank you from silence goes (Whisper on Auto)", "Thank you.", "", config = w("de"), silent = true),
            case("en: German Vielen Dank from silence stays", "Vielen Dank.", "Vielen Dank.", config = w("en"), silent = true),
            case("de: Vielen Dank from silence goes", "Vielen Dank.", "", config = w("de"), silent = true),
            case("zh: 我 from silence goes", "我", "", config = w("zh"), silent = true),
            case("en: 我 stays in English, even from silence", "我", "我", config = w("en"), silent = true),
            case("en: 你 stays in English", "你", "你", config = w("en"), silent = true),
            case("pt: a quiet E aí stays", "E aí", "E aí", config = w("pt"), nearSilent = true),
            case("pt-BR: E aí from silence goes", "E aí", "", config = w("pt-BR"), silent = true),
            case("pt: E aí, tudo bem? stays even from silence", "E aí, tudo bem?", "E aí, tudo bem?",
                config = w("pt"), silent = true),
            case("ja: a quiet おわり stays", "おわり", "おわり。", config = w("ja"), nearSilent = true),
            case("ja: おわり。おわり。 from silence goes", "おわり。おわり。", "", config = w("ja"), silent = true),
            case("ja: はい is a reply and is on no list", "はい。", "はい。", config = w("ja"), silent = true),
            // #160: turbo's Hindi noise words, one to five copies; cutLoops cuts six or more.
            case("hi: प्रवाद from silence goes", "प्रवाद", "", config = w("hi"), silent = true),
            case("hi: with a danda", "प्रवाद।", "", config = w("hi"), silent = true),
            case("hi: doubled", "प्रवाद प्रवाद", "", config = w("hi"), silent = true),
            case("hi: doubled, each with a danda", "प्रवाद। प्रवाद।", "", config = w("hi"), silent = true),
            case("hi: three and one cut short", "प्रवाद प्रवाद प्रवाद प्", "", config = w("hi"), silent = true),
            case("hi: प्रूप five times", "प्रूप प्रूप प्रूप प्रूप प्रूप", "", config = w("hi"), silent = true),
            case("hi: seven copies are a loop, cut at any level", List(7) { "प्रवाद" }.joinToString(" "), "",
                config = w("hi")),
            case("hi: doubled from louder noise stays (strict tier)", "प्रवाद प्रवाद", "प्रवाद प्रवाद",
                config = w("hi"), nearSilent = true),
            case("hi: next to real speech in one decode, it stays", "मैं घर जा रहा हूँ। प्रवाद।",
                "मैं घर जा रहा हूँ। प्रवाद।", config = w("hi"), silent = true),
            case("hi: two different noise words are not copies", "प्रवाद प्रूप", "प्रवाद प्रूप",
                config = w("hi"), silent = true),
            case("hi: a real repeat stays", "कभी कभी", "कभी कभी", config = w("hi"), silent = true),
            case("en: प्रवाद stays outside Hindi", "प्रवाद", "प्रवाद", config = w("en"), silent = true),
            case("en: copies of a phrase count as the phrase", "Thank you, thank you.", "", config = w("en"),
                silent = true),
            case("en: an outro said twice", "Thanks for watching thanks for watching", "", config = w("en"),
                nearSilent = true),
            case("ALWAYS drops ordinary ones too", "Gracias.", "",
                config = w("es").copy(phantomFilter = PhantomFilter.ALWAYS)),
            // Each recogniser's own phrases.
            case("Qwen3: The system. near-silent goes", "The system.", "", config = qwen3, nearSilent = true),
            case("Qwen3: システム in Japanese", "システム。", "", config = qwen3.copy(language = "ja"), nearSilent = true),
            case("Qwen3: The system. said aloud stays", "The system.", "The system.", config = qwen3),
            case("Ultra: The system. stays", "The system.", "The system.", config = other, silent = true),
            case("Whisper: The system. stays", "The system.", "The system.", config = w("en"), silent = true),
            case("Ultra: Thank you. stays", "Thank you.", "Thank you.", config = other, silent = true),
            case("Qwen3: Whisper's outro stays", "Thanks for watching!", "Thanks for watching!", config = qwen3,
                nearSilent = true),
            case("Canary: T S F", "T S F", "", config = canary, nearSilent = true),
            case("Whisper: T S F stays", "T S F", "T S F", config = w("de"), nearSilent = true),
            // Qwen3's leaked chat-template tokens.
            case("Qwen3: end token and what follows go", "Hello there.<|im_end|>#", "Hello there.", config = qwen3),
            case("Qwen3: leaked token after a phantom", "system<|endoftext|>#", "", config = qwen3, nearSilent = true),
            case("Qwen3: nothing before the end token", "<|endoftext|>#system", "", config = qwen3),
            case("Qwen3: another token goes", "<|zh|>你好", "你好", config = qwen3.copy(language = "zh")),
            // #105: Canary 1B v2 before sherpa patch 0009 (#109, FLEURS-el).
            case("Canary: leaked prompt tokens go",
                "Το <|startofcontext|><|startoftranscript|><|emo:undefined|><|el|><|pnc|><|noitn|> Το νοσοκομείο.",
                "Το Το νοσοκομείο.", config = canary.copy(language = "el")),
            case("Whisper: no token stripping", "Type <|endoftext|> here.", "Type <|endoftext|> here.", config = w("en")),
        ))
    }

    @Test fun hallucinationFilter() = run(listOf(
        case("phantom dropped when silent", "Thank you.", "", silent = true),
        case("ordinary phantom kept when only near-silent", "Thank you.", "Thank you.", nearSilent = true),
        case("distinctive phantom dropped when near-silent", "Thanks for watching!", "", nearSilent = true),
        case("phantom kept when speech was loud", "Thank you.", "Thank you."),
        case("several phantom sentences", "Thanks for watching! Bye.", "", silent = true),
        case("Qwen3 noise phantom dropped when near-silent", "The system is now running.", "", nearSilent = true),
        case("curly apostrophe and caps", "THANK YOU!", "", silent = true),
        case("phrase inside a real sentence survives", "Thank you for the help.", "Thank you for the help.", nearSilent = true),
        case("phantom plus real sentence survives", "Thank you. See you at five.", "Thank you. See you at five.", nearSilent = true),
        case("ALWAYS mode ignores the flag", "Thanks for watching!", "",
            config = TextProcConfig(phantomFilter = PhantomFilter.ALWAYS)),
        case("OFF mode keeps phantoms", "Thank you.", "Thank you.", nearSilent = true,
            config = TextProcConfig(phantomFilter = PhantomFilter.OFF)),
        case("blank-audio tag dropped", "[BLANK_AUDIO]", ""),
        case("square-bracket tags stripped from real text", "That's funny. [Music]", "That's funny."),
        case("parenthesised tag alone dropped", "(laughs)", ""),
        case("real parenthetical kept", "Call me (after five) tomorrow.", "Call me (after five) tomorrow."),
        case("noise caption after speech", "We need 25 millimeters long. (buzzer buzzing)", "We need 25 millimeters long."),
        case("noise caption mid-sentence", "I think (coughs) we should go.", "I think we should go."),
        case("two-word noise caption", "Hello (wind howling) there.", "Hello there."),
        case("three-word noise caption", "(soft music playing) Welcome back.", "Welcome back."),
        case("capitalised noise caption", "Nice. (Laughs)", "Nice."),
        case("all-caps caption", "(MUSIC PLAYING) Hello there.", "Hello there."),
        case("unknown all-caps word in brackets", "Hi (BLANK_AUDIO)", "Hi"),
        case("parenthetical with a sound word is kept", "The (music was loud) part.", "The (music was loud) part."),
        case("lowercase parenthetical kept", "See the notes (page 4) first.", "See the notes (page 4) first."),
        case("asterisk caption alone dropped", "* Musik *", ""),
        case("asterisk captions alone dropped", "*Klopfen* *Gelach*", ""),
        case("asterisk caption with a sound word dropped", "*groan*", ""),
        case("asterisk group without a known sound word kept", "*Hiereräusch*", "*Hiereräusch*", nearSilent = true),
        case("asterisk noise caption after speech", "Hello there. *coughs*", "Hello there."),
        case("asterisk word in a sentence kept", "That was *really* good.", "That was *really* good."),
        case("asterisk word alone kept", "*important*", "*Important*"),
        case("asterisk word alone kept when near-silent", "*important*", "*Important*", nearSilent = true),
        case("asterisk capitals kept", "*IMPORTANT*", "*IMPORTANT*"),
        case("asterisk name kept", "*Felix*", "*Felix*"),
        case("asterisks around digits kept", "5 * 3 * 2", "5 * 3 * 2"),
        case("lone brackets from hum", "( ( ( ( (", ""),
        case("one lone bracket", "(", ""),
        case("noise caption kept when filter OFF", "Hi (buzzing)", "Hi (buzzing)",
            config = TextProcConfig(phantomFilter = PhantomFilter.OFF)),
        case("music notes", "♪ ♪", ""),
        case("tags kept when filter OFF", "[BLANK_AUDIO]", "[BLANK_AUDIO]",
            config = TextProcConfig(phantomFilter = PhantomFilter.OFF)),
        case("punctuation-only result is nothing", "...", ""),
        case("whitespace-only is nothing", "   ", ""),
    ))

    /** Loops from the #14/#15 host benchmark outputs (tools/asr-bench), shortened. */
    @Test fun decoderLoops() = run(listOf(
        case("Canary letter loop to the token cap is dropped", "E ".repeat(135).trim(), ""),
        case("loop after real words is cut from its start", "It was the " + "T ".repeat(40).trim(), "It was the"),
        case("loop with trailing punctuation", "Get Get Get Get Get Get Get Get.", ""),
        case("filler loop keeps what came before", "Um, " + "Uh, ".repeat(54).trim(), "Um",
            config = TextProcConfig(removeFillers = false)),
        case("recovered loop keeps one copy", "No " + "the ".repeat(12) + "scrolling was uh different",
            "No the scrolling was different"),
        case("letter loop before real words is dropped whole", "T ".repeat(32) + "Looks a bit like a.",
            "Looks a bit like a."),
        case("loop cut short by the token cap", "Um, " + "Uh, ".repeat(54) + "U", "Um",
            config = TextProcConfig(removeFillers = false)),
        case("Whisper letter loop after a word", "XL, " + "X, ".repeat(9) + "X", "XL"),
        // Whisper on 1.7 s of stop-flush noise on the Pixel 8a (#20). "It's" keys as "its", not
        // "it", so it isn't part of the loop and stays.
        case("stop-flush loop after a different word", "It's it it it it it it it it", "It's"),
        case("two-letter cycle to the cap", "It was " + "S E ".repeat(40) + "S", "It was"),
        case("two-word stutter keeps one copy", "I think " + "you know ".repeat(7) + "it works", "I think you know it works"),
        case("a short spelled name stays", "my name is S M I T H", "My name is S M I T H"),
        case("five repeats are speech", "no no no no no", "No no no no no"),
        case("repeated digits are speech", "call five five five five five five zero one four two",
            "Call 555-555-0142"),
        case("repeated digit characters are speech", "PIN 0 0 0 0 0 0", "PIN 0 0 0 0 0 0"),
        case("three repeats are speech", "yeah yeah yeah", "Yeah yeah yeah"),
        // #299: a one-syllable word is not a stray letter, and vowel signs tell words apart.
        case("recovered Korean loop keeps one copy", "네 네 네 네 네 네 알겠습니다", "네 알겠습니다", config = plain),
        case("recovered Hindi loop keeps one copy", "जी जी जी जी जी जी ठीक है", "जी ठीक है", config = plain),
        case("words with different vowel signs are not a loop", "का की के का की कु कि", "का की के का की कु कि", config = plain),
        case("different words are not a loop", "a b c d e f g h", "A b c d e f g h"),
        case("loops kept when filter OFF", "E E E E E E E", "E E E E E E E",
            config = TextProcConfig(phantomFilter = PhantomFilter.OFF)),
    ))

    /** Loops with no spaces in them (#37): units glued by punctuation, runs of one letter. */
    @Test fun loopsWithoutSpaces() {
        // Whisper turbo on English meeting audio (#37 multilingual run), verbatim.
        val xlsx = "It's an " + "xlsx.".repeat(29) + "xxlsx.xx.xxx.xxx.xxx.xxxx." + "x".repeat(46)
        val cases = listOf(
            Triple("Whisper unit loop and its degenerate tail keep one copy", xlsx, "It's an xlsx"),
            // Nemotron 3.5 on Chinese (#37), verbatim.
            Triple("Thai letter run inside Chinese goes whole", "港神อออออออออออออออ出道近二十年", "港神出道近二十年"),
            Triple("letter run at the very end", "我们走吧" + "อ".repeat(40), "我们走吧"),
            Triple("letter run alone leaves nothing", "อ".repeat(200), ""),
            Triple("letter run as its own word", "It was " + "a".repeat(30) + " fine", "It was fine"),
            Triple("mixed scripts and words", "Hello 港神" + "อ".repeat(20) + "出道 world", "Hello 港神出道 world"),
            Triple("a removed last word takes the comma before it", "Hello, " + "อ".repeat(20), "Hello"),
            Triple("…and a CJK comma", "你好， " + "อ".repeat(20), "你好"),
            Triple("a removed word mid-sentence keeps the comma", "Hello, " + "อ".repeat(20) + " world", "Hello, world"),
            Triple("drawn-out word keeps one letter", "Nooooooooooooo!", "No!"),
            Triple("drawn-out kana after kana", "すごい" + "い".repeat(12), "すごい"),
            Triple("drawn-out kana after kanji", "凄い" + "い".repeat(12), "凄い"),
            Triple("unit loop before more text in the same word", "你好".repeat(7) + "，我是小明", "你好，我是小明"),
            Triple("unit copy cut short by the cap", "Open " + "xlsx.".repeat(8) + "xl", "Open xlsx"),
            Triple("punctuation after the loop stays", "Open the file." + "docx.".repeat(8), "Open the file.docx."),
            Triple("hyphen-joined unit loop", "It's a " + "bye-".repeat(9) + "bye now", "It's a bye now"),
            Triple("many laughs become one", "ha".repeat(10), "ha"),
        )
        val failures = cases.mapNotNull { (name, input, expected) ->
            val actual = Phantoms.cutLoops(input)
            if (actual == expected) null else "$name: expected <$expected> but was <$actual>"
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))

        val survivors = listOf(
            "haha", "lalala", "hahahaha", "bye-bye", "so-so", "tsk tsk", "can-can", "Baden-Baden", "pooh-pooh",
            "xlsx.xlsx.xlsx.xlsx.xlsx", "1.1.1.1", "1.1.1.1.1.1.1.1.1", "a.b.c.d", "...", "!!!", "!!!!!!!!!!!!",
            "……………", "謝謝", "谢谢谢谢", "哈哈哈哈哈哈", "ㅋㅋㅋㅋㅋㅋㅋㅋ", "www", "wwwwwwww", "zzz", "Hmmmm",
            "Hmmmmmmmmm", "aaaa", "1000000", "100000000000000", "wwww.example.com", "ーーー", "あ" + "ー".repeat(12),
            "Mississippi", "Ich habe Baden-Baden besucht.", "ok so it's an xlsx file",
        )
        for (s in survivors) assertSame(s, Phantoms.cutLoops(s), "changed <$s>")

        // Through the pipeline: Finals and partials both get the cut.
        run(listOf(case("Final", xlsx, "It's an xlsx"), case("Final, Chinese", "港神อออออออออออออออ出道近二十年", "港神出道近二十年")))
        assertEquals("It's an xlsx", TextPipeline(TextProcConfig()).cleanPartial(xlsx))
    }

    /** Live partials: only normalisation, sound tags and loops (#19). */
    @Test fun cleanPartial() {
        val cases = listOf(
            Triple("loop at the end is removed", "It was the " + "E ".repeat(20).trim(), "It was the"),
            Triple("loop alone leaves nothing", "E ".repeat(40).trim(), ""),
            Triple("recovered stutter keeps one copy", "No " + "the ".repeat(8) + "scrolling", "No the scrolling"),
            Triple("noise caption stripped", "Hello (buzzing) there", "Hello there"),
            Triple("tag alone leaves nothing", "[BLANK_AUDIO]", ""),
            Triple("whitespace normalised", "  hello \n  wor ", "hello wor"),
            // The 3-repeat tail cut is the stabilizer's (#28), not cleanPartial's.
            Triple("tail repeat left to the stabilizer", "this is a test test test", "this is a test test test"),
            // No capitalisation, fillers, numbers or phantom drop: the Final does those.
            Triple("ordinary text unchanged", "um so twenty five thank you", "um so twenty five thank you"),
        )
        val pipeline = TextPipeline(TextProcConfig())
        val failures = cases.mapNotNull { (name, input, expected) ->
            val actual = pipeline.cleanPartial(input)
            if (actual == expected) null else "$name: expected <$expected> but was <$actual>"
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))

        val off = TextPipeline(TextProcConfig(phantomFilter = PhantomFilter.OFF))
        assertEquals("E E E E E E E (buzzing)", off.cleanPartial(" E E E E E E E  (buzzing)"))
    }

    /** The live-partial tail cut (#28): three repeats at the end keep one copy; Finals need six. */
    @Test fun tailRepeats() {
        val cases = listOf(
            Triple("tail repeat keeps one copy", "this is a test test test", "this is a test"),
            Triple("seven repeats keep one copy", "this is a" + " test".repeat(7), "this is a test"),
            Triple("tail repeat of a block", "go to the shop the shop the shop", "go to the shop"),
            Triple("a word cut short, and the comma after the kept copy", "a test, test, test, te", "a test"),
            Triple("tail repeat with an unfinished block", "the shop the shop the shop the sh", "the shop"),
            Triple("tail repeat with a whole first word after it", "the shop the shop the shop the", "the shop"),
            Triple("two repeats stay", "yeah yeah", "yeah yeah"),
            Triple("repeat before the end stays", "no no no I said", "no no no I said"),
            Triple("tail digits stay", "call five five five", "call five five five"),
            // #311: in every language.
            Triple("Spanish digits stay", "llama al cinco cinco cinco", "llama al cinco cinco cinco"),
            Triple("Portuguese digits stay", "três três três", "três três três"),
            Triple("German digits stay", "null drei drei drei", "null drei drei drei"),
            Triple("Russian digits stay", "пять пять пять", "пять пять пять"),
            Triple("Hindi digits stay", "नौ नौ नौ", "नौ नौ नौ"),
            Triple("Korean digits stay", "공 공 공", "공 공 공"),
            Triple("a filler that is also Portuguese for one still goes", "so um um um", "so um"),
            Triple("a Hindi loop of a word that is also two still goes", "बोले दो दो दो दो", "बोले दो"),
            Triple("single-letter tail goes", "It was E E E", "It was"),
            Triple("but I and a are words", "and then I I I", "and then I"),
            Triple("a Korean syllable is a word", "네 네 네", "네"),
            Triple("a Hindi word with a vowel sign is a word", "जी जी जी", "जी"),
            Triple("a bare Devanagari letter is a word", "न न न", "न"),
            Triple("a Chinese character is a word", "好 好 好", "好"),
            Triple("a stray Cyrillic letter still goes", "вот т т т", "вот"),
            Triple("different vowel signs are different words", "राम का की के", "राम का की के"),
            // whisper-base-en on LibriSpeech 3729-6852-0003 (#28 harness).
            Triple("punctuation after the repeats goes too", "pronounced \"skura\" and \"s\" and \"s\" and \"s\" and \"",
                "pronounced \"skura\" and \"s\""),
            Triple("punctuation alone at the end stays", "a test -", "a test -"),
            Triple("ordinary text unchanged", "um so twenty five thank you", "um so twenty five thank you"),
        )
        val failures = cases.mapNotNull { (name, input, expected) ->
            val actual = Phantoms.cutTailRepeats(input)
            if (actual == expected) null else "$name: expected <$expected> but was <$actual>"
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    /** Whisper starting over at the end of a decode (#77): only an unfinished restart of the first sentence goes. */
    @Test fun restarts() {
        val ja = "昆虫学者はこの昆虫群について昆虫という名称を正式な意味で使用しています。"
        val cases = listOf(
            // FLEURS ja 3321843553379073107: the loop guard's first copy (host and Pixel 6a).
            Triple("restart after the loop guard", ja + "昆虫学者は", ja),
            Triple("restart said twice", "文明とは、人々の文化のことです。文明とは、文明とは", "文明とは、人々の文化のことです。"),
            // The loop guard keeps a whole copy of the looping phrase, comma and all.
            Triple("restart ending in a comma", "文明とは、人々の文化のことです。文明とは、", "文明とは、人々の文化のことです。"),
            Triple("restart ending in a comma, spaced", "Well, I think so. Well,", "Well, I think so."),
            // FLEURS hr 8542158325946402813 and 15912621191975910264.
            Triple("one-word restart", "Apija je glavni grad Samoe. Ima 40.000 stanovnika. Apija",
                "Apija je glavni grad Samoe. Ima 40.000 stanovnika."),
            Triple("restart in Hindi", "कैलिफोर्निया के गवर्नर ने बिल पर हस्ताक्षर किए। कैलिफोर्निया के",
                "कैलिफोर्निया के गवर्नर ने बिल पर हस्ताक्षर किए।"),
            Triple("case and commas aside", "Well, I think so. It works. well I", "Well, I think so. It works."),
            // Real repeats stay (disfl, LibriSpeech test-other 533-131556-0002).
            Triple("a sentence said twice stays", "But it is true. I hate him. I hate him.", "But it is true. I hate him. I hate him."),
            Triple("a short sentence twice, no full stop", "That one. That one", "That one. That one"),
            Triple("the whole first sentence again stays", ja + ja.dropLast(1), ja + ja.dropLast(1)),
            Triple("reduplication stays", "बच्चे कभी कभी", "बच्चे कभी कभी"),
            Triple("Japanese reduplication stays", "今日はいろいろ考えました。いろいろ", "今日はいろいろ考えました。いろいろ"),
            Triple("a restart that is reduplication still goes", "いろいろ考えました。いろいろ", "いろいろ考えました。"),
            Triple("very very stays", "It was very very good. Very very", "It was very very good. Very very"),
            Triple("a finished last sentence stays", "I went home. I went.", "I went home. I went."),
            Triple("a finished question in Arabic stays", "كيف حالك اليوم. كيف حالك؟", "كيف حالك اليوم. كيف حالك؟"),
            Triple("a last sentence that ends in an ellipsis stays", "I went home. I went…", "I went home. I went…"),
            Triple("a quoted last sentence stays", "I went home. \"I went.\"", "I went home. \"I went.\""),
            Triple("a piece that isn't the first sentence's start stays", "I went home. Then we", "I went home. Then we"),
            Triple("a word cut short stays", "Sundarbans is big. Sundar", "Sundarbans is big. Sundar"),
            Triple("one sentence stays", "I went home and I", "I went home and I"),
            Triple("one character stays", "私は行きました。私", "私は行きました。私"),
            Triple("empty", "", ""),
        )
        val failures = cases.mapNotNull { (name, input, expected) ->
            val actual = Phantoms.cutRestart(input)
            if (actual == expected) null else "$name: expected <$expected> but was <$actual>"
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    @Test fun fillers() = run(listOf(
        case("leading capitalised filler hands over its capital", "Um, I think so.", "I think so."),
        case("filler between commas", "I was, uh, going home.", "I was going home."),
        case("filler after a comma", "Yes, um I agree.", "Yes, I agree."),
        case("filler before a full stop", "I think, uh.", "I think."),
        case("filler mid-sentence", "It is um fine.", "It is fine."),
        case("repeated fillers", "Um, uh, so it works.", "So it works."),
        case("filler after a sentence", "Right. Uh, so next.", "Right. So next."),
        case("filler as its own sentence", "I went there. Um. And then I left.", "I went there. And then I left."),
        case("filler as its own sentence after a question", "Really? Um.", "Really?"),
        case("two fillers as sentences", "Yes. Um. Uh. No.", "Yes. No."),
        case("a spaced ellipsis is not a filler's stop", "wait . . . what", "Wait... what"),
        case("a spaced comma after an abbreviation stays", "the U.S. , and Canada", "The U.S., and Canada"),
        case(".NET after a sentence stays", "Yes. .NET is it.", "Yes. .NET is it."),
        case("filler alone", "Um.", ""),
        case("um inside words is safe", "Umbrellas and summer drums.", "Umbrellas and summer drums."),
        case("uh-oh is not a filler", "Uh-oh, it broke.", "Uh-oh, it broke."),
        case("uh huh means yes, with a space too", "Uh huh. Sounds good.", "Uh huh. Sounds good."),
        case("uh huh mid-sentence", "She said uh huh and left.", "She said uh huh and left."),
        case("all-caps ER is a word", "Take him to the ER now.", "Take him to the ER now."),
        case("err is a word", "To err is human.", "To err is human."),
        case("mm is millimetres", "It is 5 mm wide.", "It is 5 mm wide."),
        case("filler with ellipsis", "So um... we wait.", "So we wait."),
        case("hmm", "Hmm, let me check.", "Let me check."),
        case("fillers kept when off", "Um, hi.", "Um, hi.", config = TextProcConfig(removeFillers = false)),
        case("custom filler list", "Like, it was ok.", "It was ok.",
            config = TextProcConfig(fillerWords = listOf("like"))),
        case("default list not used with a custom one", "Um, fine.", "Um, fine.",
            config = TextProcConfig(fillerWords = listOf("like"))),
    ))

    /** #41: the English-only rules are skipped for other languages; the rest runs everywhere. */
    @Test fun languages() {
        val de = TextProcConfig(language = "de", spokenPunctuation = true)
        val fr = TextProcConfig(language = "fr", spokenPunctuation = true)
        val es = TextProcConfig(language = "es", spokenPunctuation = true)
        val ja = TextProcConfig(language = "ja", spokenPunctuation = true)
        val tr = TextProcConfig(language = "tr")
        run(listOf(
            case("de: er is he, not a filler", "Er sagt, er kommt morgen.", "Er sagt, er kommt morgen.", config = de),
            case("en: the same er is a filler", "Er sagt, er kommt morgen.", "Sagt, kommt morgen.",
                config = TextProcConfig()),
            case("de: English commands don't fire", "Das war gut. Scratch that. New line.",
                "Das war gut. Scratch that. New line.", config = de),
            case("de: English number words stay", "Die Band heißt twenty one pilots.",
                "Die Band heißt twenty one pilots.", config = de),
            case("de: spoken punctuation off", "Die Periode period", "Die Periode period", config = de),
            case("fr: hm and ah stay", "Hm, ah bon, d'accord.", "Hm, ah bon, d'accord.", config = fr),
            case("fr: keeps the space before ! and :", "Attention : c'est chaud !", "Attention : c'est chaud !", config = fr),
            case("fr: still tidies the space before a comma", "Oui , bien sûr.", "Oui, bien sûr.", config = fr),
            case("en: removes the space before ?", "And then ?", "And then?", config = TextProcConfig()),
            case("fr: joins and capitalises", "et après ?", "C'est fini. Et après ?", before = "C'est fini.", config = fr),
            case("es: ah stays", "Ah, ya entiendo, er, no.", "Ah, ya entiendo, er, no.", config = es),
            case("es: numbers stay words", "Son twenty five euros.", "Son twenty five euros.", config = es),
            // #181: Turkish has number rules of its own; English ones don't run on it, nor Turkish ones elsewhere.
            case("tr: numbers as digits", "yüzde yirmi beşi bin dokuz yüz altmış yedide",
                "%25'i 1967'de", config = tr),
            case("tr: off with numbersAsDigits off", "on gün", "On gün", config = tr.copy(numbersAsDigits = false)),
            case("tr: English number words stay", "twenty five", "Twenty five", config = tr),
            case("de: Turkish number words stay", "yirmi beş", "Yirmi beş", config = de),
            case("ja: passes through", "えーと、明日は雨です。", "えーと、明日は雨です。", config = ja),
            case("ja: an English filler in Japanese output stays", "Um、明日です。", "Um、明日です。", config = ja),
            case("de: sound tags still go", "[Musik] Hallo zusammen.", "Hallo zusammen.", config = de),
            case("de: hallucination filter still drops", "Thank you.", "", config = de, silent = true),
            case("de: dictionary still applies", "ich nutze kubernetes", "Ich nutze Kubernetes",
                config = de.copy(replacements = listOf(Replacement("kubernetes", "Kubernetes")))),
            case("de: snippets still apply", "meine adresse", "Hauptstraße 1",
                config = de.copy(snippets = listOf(Snippet("meine adresse", "Hauptstraße 1")))),
            case("region tag en-GB is English", "Um, twenty five.", "25.", config = TextProcConfig(language = "en-GB")),
            case("region tag de-AT is not", "Er kommt.", "Er kommt.", config = TextProcConfig(language = "de-AT")),
            case("unknown language skips the English rules", "Um, er kommt.", "Um, er kommt.",
                config = TextProcConfig(language = "")),
        ))
    }

    /** #223: a partial still being spoken gets no sentence end; the finished utterance does. */
    @Test fun `a Japanese partial has no full stop yet`() {
        val ja = TextPipeline(TextProcConfig(language = "ja"))
        assertEquals("今日はいい天気", ja.process("今日は いい天気", partial = true).insert)
        assertEquals("今日はいい天気。", ja.process("今日は いい天気").insert)
    }

    /** #60: Parakeet ja's raw output, from the FLEURS-ja and homophone benchmark runs. */
    @Test fun japanese() {
        val ja = TextProcConfig(language = "ja")
        val pja = ja.copy(lowerCaseLatin = true)
        val jaSnippet = pja.copy(snippets = listOf(Snippet("メール", "max@example.com"), Snippet("住所", "東京都")))
        run(listOf(
            // <unk>, any language.
            case("ja: <unk> removed", "中世の終<unk>に向かって", "中世の終に向かって。", config = ja),
            case("ja: <unk> between spaces leaves no space", "骨 <unk> う品", "骨う品。", config = ja),
            case("en: <unk> removed", "The <unk> report is ready.", "The report is ready."),
            case("<unk> alone is nothing", "<unk>", "", config = ja),
            // #105: Parakeet Ultra's, from FLEURS-uk/ru/el (#109). Between two letters it was a quote or a dash.
            case("uk: <unk> between two words is a space", "що означає<unk>цивільний<unk>, що",
                "Що означає цивільний, що", config = TextProcConfig(language = "uk")),
            case("ru: before a capital too", "получила название<unk>Операция драгун<unk>.",
                "Получила название Операция драгун.", config = TextProcConfig(language = "ru")),
            case("ru: before a space it just goes", "Ионы водорода<unk> это протоны.", "Ионы водорода это протоны.",
                config = TextProcConfig(language = "ru")),
            case("hi: after a vowel sign too", "की<unk>बात", "की बात", config = TextProcConfig(language = "hi")),
            case("el: word-final <unk> goes", "λόγω ενεφαλική<unk> βλάβη<unk> είναι", "Λόγω ενεφαλική βλάβη είναι",
                config = TextProcConfig(language = "el")),
            // Sentence end.
            case("ja: 。 appended after kana", "明日来ますか", "明日来ますか。", config = ja),
            case("ja: 。 appended after kanji", "今日は雨", "今日は雨。", config = ja),
            case("ja: 。 appended after a digit", "会議は3時", "会議は3時。", config = ja),
            case("ja: 。 not doubled", "今日は雨です。", "今日は雨です。", config = ja),
            case("ja: nothing after ？", "本当ですか？", "本当ですか？", config = ja),
            case("ja: nothing after !", "すごい!", "すごい!", config = ja),
            case("ja: nothing after 、", "それで、", "それで、", config = ja),
            case("ja: nothing after a closing quote", "彼は「はい」", "彼は「はい」", config = ja),
            case("ja: nothing after …", "それは…", "それは…", config = ja),
            // Snippets.
            case("ja: nothing after a snippet", "連絡先は、メール", "連絡先は、max@example.com", config = jaSnippet),
            case("ja: a snippet's letters are not acronyms", "住所 メール", "東京都 max@example.com", config = jaSnippet),
            case("en: no full stop added", "see you tomorrow", "See you tomorrow"),
            case("unknown language: no 。", "今日は雨", "今日は雨", config = TextProcConfig(language = "")),
            // うん: the pre-speech one is dropped in the app (FinishedUtterances), never here.
            case("ja: a lone うん reply kept", "うん", "うん。", config = ja),
            case("ja: うんうん kept after text", "うんうん", "今日は雨です。うんうん。", before = "今日は雨です。", config = ja),
            // Acronyms: only for Parakeet ja (lowerCaseLatin), whose vocabulary has no capitals.
            case("ja: fbi", "fbiの捜査官", "FBIの捜査官。", config = pja),
            case("ja: letters and digits", "f1とm16", "F1とM16。", config = pja),
            case("ja: one letter inside katakana", "ジョンfケネディ", "ジョンFケネディ。", config = pja),
            case("ja: four letters", "usocの選手", "USOCの選手。", config = pja),
            case("ja: five letters stay", "それでsafariを開く", "それでsafariを開く。", config = pja),
            case("ja: mixed case stays", "新しいiPhoneとpH", "新しいiPhoneとpH。", config = pja),
            case("ja: digit first stays", "11nの規格", "11nの規格。", config = pja),
            case("ja: acronym at the end", "それはemo", "それはEMO。", config = pja),
            case("ja: Whisper's lower case stays", "webサイトでdesuと書く", "webサイトでdesuと書く。", config = ja),
            case("en: short lower-case words stay", "the fbi and f1", "The fbi and f1"),
            case("ja: no sentence capitals on Latin words", "iPhoneを買った", "iPhoneを買った。", config = ja),
            case("ja: a dictionary entry keeps its lower case", "えぬぴーえむ", "npm。",
                config = ja.copy(replacements = listOf(Replacement("えぬぴーえむ", "npm")))),
            case("ja: a dictionary replacement is not upper-cased", "ページは gh です", "ページは github です。",
                config = pja.copy(replacements = listOf(Replacement("gh", "github")))),
            case("ja: acronyms still run around a replacement", "fbi と gh", "FBI と github。",
                config = pja.copy(replacements = listOf(Replacement("gh", "github")))),
            // English heard on a Japanese phone (Ultra, or Whisper on Auto): no Japanese rules.
            case("ja: English speech stays English", "the app is ok", "The app is ok", config = ja),
            case("ja: English speech stays English, Parakeet flags too", "the app is ok", "The app is ok",
                config = pja),
            case("ja: English after Japanese gets its space and capital", "and it was great", "東京。 And it was great",
                before = "東京。", config = ja),
            // Spacing.
            case("ja: space between kana and kanji removed", "静かに まを開けた", "静かにまを開けた。", config = ja),
            case("ja: space next to Latin kept", "ジョン f ケネディ", "ジョン F ケネディ。", config = pja),
            case("zh: in-utterance space kept outside Japanese", "你好 世界", "你好 世界", config = TextProcConfig(language = "zh")),
            // #234: X-ASR writes a space after each comma, and after an occasional 。 mid-utterance.
            case("zh: X-ASR's space after a full-width comma goes", "今天天气很好， 我们去公园吧", "今天天气很好，我们去公园吧",
                config = TextProcConfig(language = "zh")),
            case("zh: and after a full stop mid-utterance", "我到了。 你呢？ 好的", "我到了。你呢？好的",
                config = TextProcConfig(language = "zh")),
            case("zh: in any phone language", "你好， 世界", "你好，世界", config = TextProcConfig(language = "en")),
            case("zh: a space after a full-width comma before Latin stays", "我用的是， iPhone", "我用的是， iPhone",
                config = TextProcConfig(language = "zh")),
            case("zh: an ASCII comma's space stays", "你好, 世界", "你好, 世界", config = TextProcConfig(language = "zh")),
            Case("ja: no space between utterances", listOf("今日は雨です", "明日も雨です"), "今日は雨です。明日も雨です。", config = ja),
            case("ja: space before Latin after 。", "fbiです", "以上。 FBIです。", before = "以上。", config = pja),
            case("no joining space at a script switch only when both sides are CJK", "and it was great",
                "東京 and it was great", before = "東京", config = TextProcConfig(language = "en")),
            case("ja: no space before a full-width mark", "？", "本当？", before = "本当", config = ja),
            case("zh: no joining space, whatever the language", "明天见。", "你好。明天见。", before = "你好。",
                config = TextProcConfig(language = "zh")),
            case("half-width katakana joins without a space", "ｶﾀｶﾅ", "ｶﾀｶﾅｶﾀｶﾅ", before = "ｶﾀｶﾅ",
                config = TextProcConfig(language = "")),
            case("prolonged sound mark joins without a space", "です", "ラーメンーです", before = "ラーメンー",
                config = TextProcConfig(language = "")),
            case("ko: Hangul keeps its joining space", "내일 봐요.", "안녕하세요. 내일 봐요.", before = "안녕하세요.",
                config = TextProcConfig(language = "ko")),
            Case("en: English joins unchanged", listOf("Hello there.", "how are you?"), "Hello there. How are you?"),
        ))
        // Partials get <unk> removed but never 。.
        val p = TextPipeline(pja)
        assertEquals("中世の終に向かって", p.cleanPartial("中世の終<unk>に向かって"))
        assertEquals("означає цивільний,", p.cleanPartial("означає<unk>цивільний<unk>,"))
        assertEquals("うん", p.cleanPartial("うん"))
        assertEquals("fbiの", p.cleanPartial("fbiの"))
    }

    @Test fun spokenCommands() = run(listOf(
        case("new line", "Dear John, new line, thanks for everything.", "Dear John,\nThanks for everything."),
        case("new line drops Whisper's period before it (#99)", "Hello. New line. How are you?", "Hello\nHow are you?"),
        case("new line keeps ? and !", "Really? New line. Yes!", "Really?\nYes!"),
        case("new line keeps an ellipsis", "Wait... new line more", "Wait...\nMore"),
        case("new line keeps a period already in the field", "New line. World.", "Hello.\nWorld.", before = "Hello."),
        case("new line keeps an abbreviation's period", "We meet at 9 a.m. New line. Bring coffee.", "We meet at 9 a.m.\nBring coffee."),
        case("new line keeps U.S.", "I live in the U.S. New line. Ok.", "I live in the U.S.\nOk."),
        case("new line drops the period after a one-letter word", "Plan B. New line. Go.", "Plan B\nGo."),
        case("a mark after a space that starts a word stays", "new line .NET rocks", "Hi\n.NET rocks", before = "Hi"),
        case("newline as one word", "one newline two", "One\nTwo"),
        case("new paragraph", "First part. New paragraph. Second part.", "First part\n\nSecond part."),
        case("new paragraph after new line is one blank line", "A new line new paragraph B", "A\n\nB"),
        case("new paragraph after existing text", "New paragraph. Hello.", "Intro.\n\nHello.", before = "Intro."),
        case("new line with trailing space before it", "new line", "Hi\n", before = "Hi "),
        case("commands off", "Hello new line world", "Hello new line world",
            config = TextProcConfig(spokenCommands = false)),
        case("scratch that removes previous sentence in the same utterance",
            "I'll come at five. Scratch that. I'll come at six.", "I'll come at six."),
        case("scratch that removes previous sentence of earlier text",
            "Scratch that.", "First one.", dictated = "First one. Second one."),
        case("scratch that at the start with nothing before", "Scratch that. Hello.", "Hello."),
        case("scratch that on unpunctuated text removes it all", "scratch that", "", dictated = "hello there"),
        case("scratch that twice", "Scratch that, scratch that.", "One.", dictated = "One. Two. Three."),
        case("scratch that removes a line break first", "Scratch that.", "Hello.", dictated = "Hello.\n"),
        case("scratch that stops at a line break", "Scratch that.", "Line one\n", dictated = "Line one\nLine two"),
        case("scratch that mid-utterance without punctuation", "one two scratch that three", "Three"),
        case("scratch that with a quoted sentence end", "Scratch that.", "He said \"hi.\"",
            dictated = "He said \"hi.\" Then left."),
        // Known limitation (README): the phrase fires in ordinary speech too.
        case("scratch that fires even in ordinary speech", "Scratch that itch.", "Itch."),
        case("scratched is not scratch", "I scratched that.", "I scratched that."),
        case("scratch that's is speech", "Scratch that's a good idea.", "Keep. Scratch that's a good idea.", before = "Keep."),
        case("new line's is speech", "The new line's color", "The new line's color"),
    ))

    /** #164, as a caller that doesn't say what its session dictated sees it: all of `before` stays. */
    @Test fun scratchKeepsTypedText() {
        val p = TextPipeline(TextProcConfig())
        val typed = "Hello there how are you"
        assertEquals(typed, p.process("scratch that", before = typed).applyTo(typed))
    }

    /** #164: "scratch that" removes only what this listening session dictated. */
    @Test fun scratchStaysInTheSession() = run(listOf(
        case("only the session's text goes, back to where it started", "Scratch that.", "Hello there how are you",
            before = "Hello there how are you", dictated = " fine thanks"),
        case("within the session it still stops at a sentence end", "Scratch that.", "Hi. One.",
            before = "Hi.", dictated = " One. Two."),
        case("a sentence end in the typed text is no limit for the session's", "Scratch that.", "Typed. More typed",
            before = "Typed. More typed", dictated = " and dictated"),
        case("a typed line break stays", "Scratch that.", "Typed.\n", before = "Typed.\n"),
        case("a typed line break stays when a dictated one goes", "new line scratch that", "Typed.\n", before = "Typed.\n"),
        case("a typed trailing space stays", "Scratch that.", "Typed ", before = "Typed ", dictated = "dictated"),
        case("twice: the second finds nothing of the session left", "Scratch that, scratch that.", "Typed. Text",
            before = "Typed. Text", dictated = " one. Two."),
        case("in the same utterance", "one two scratch that three", "Typed three", before = "Typed"),
        case("several commands", "one new line two scratch that scratch that scratch that scratch that", "Typed", before = "Typed"),
        case("a line break that took a typed space is the session's", "new line scratch that", "Hi", before = "Hi "),
        case("a spoken mark that replaced a typed one is the session's", "comma scratch that", "Hi",
            before = "Hi.", config = punct),
        Case("across utterances of one session", listOf("fine thanks", "and you", "scratch that"), "Typed",
            before = "Typed"),
        Case("across utterances, back to the session's last sentence end",
            listOf("One.", "Two and", "three", "scratch that"), "Typed One.", before = "Typed"),
    ))

    @Test fun spokenPunctuation() = run(listOf(
        case("period and question mark", "hello period how are you question mark", "Hello. How are you?", config = punct),
        case("comma", "yes comma I agree", "Yes, I agree", config = punct),
        case("spoken comma replaces Whisper's", "Hello, comma, how are you?", "Hello, how are you?", config = punct),
        case("spoken period replaces Whisper's comma", "I'm done, period.", "I'm done.", config = punct),
        case("exclamation point", "wow exclamation point", "Wow!", config = punct),
        case("full stop", "that's all full stop", "That's all.", config = punct),
        case("colon and semicolon", "note colon one semicolon two", "Note: one; two", config = punct),
        case("off by default: period is a word", "The trial period ended.", "The trial period ended."),
        case("on: period is punctuation even mid-sentence", "the trial period ended", "The trial. Ended", config = punct),
        case("spoken period after typed space", "period", "Done.", before = "Done ", config = punct),
        case("a period said before new line stays (#99)", "I'm done period new line next", "I'm done.\nNext", config = punct),
    ))

    /** #163: an utterance of commands only changes the text but adds no words; Auto-stop goes on listening. */
    @Test fun addsWords() {
        data class W(val utterance: String, val before: String, val adds: Boolean, val config: TextProcConfig = TextProcConfig())
        val off = TextProcConfig(spokenCommands = false)
        val cases = listOf(
            W("Scratch that.", "One. Two.", false),
            W("New line.", "Hello.", false),
            W("New paragraph.", "Hello.", false),
            W("comma", "Hello", false, punct),
            W("Question mark.", "Really", false, punct),
            W("hello new line", "", true),
            W("Scratch that. Six.", "Five.", true),
            W("42", "", true),
            W("東京", "", true),
            W("Thank you.", "", false), // a phantom from silent audio: process returns NONE
            // Commands off: "new line" is text, and ends the session.
            W("New line.", "Hello.", true, off),
            W("comma", "Hello", true),
        )
        val failures = cases.mapNotNull { c ->
            val edit = TextPipeline(c.config).process(c.utterance, c.before, silent = c.utterance == "Thank you.", dictated = c.before.length)
            if (edit.addsWords == c.adds) null else "$c: $edit"
        }
        if (failures.isNotEmpty()) fail(failures.joinToString("\n"))
    }

    @Test fun replacements() {
        val rules = TextProcConfig(
            replacements = listOf(
                Replacement("kubernetes", "Kubernetes"),
                Replacement("git hub", "GitHub"),
                Replacement("new york", "New York City"),
                Replacement("york", "Yorkshire"),
                Replacement("teh", "the"),
                Replacement("cafe", "café"),
                Replacement("don", "Donald"),
                Replacement("basically", ""),
                Replacement("sed", "C:\\temp\\$1"),
                Replacement("naïve", "naive"),
                Replacement("re\u0301sume\u0301", "CV"), // typed with combining accents
                Replacement("Zoe\u0308", "Zoë"),
                Replacement("zoë", "shadowed"), // same phrase as the line above once both are NFC
            ),
        )
        run(listOf(
            case("verbatim when target has capitals", "i use kubernetes daily", "I use Kubernetes daily", config = rules),
            case("multi-word source, flexible whitespace", "push to git  hub", "Push to GitHub", config = rules),
            case("overlapping: longest wins", "I love new york", "I love New York City", config = rules),
            case("overlapping: shorter still works alone", "Old york is nice", "Old Yorkshire is nice", config = rules),
            case("case follows match: lower", "fix teh bug", "Now fix the bug", before = "Now", config = rules),
            case("case follows match: title", "Teh end", "The end", config = rules),
            case("case follows match: all caps", "TEH END", "THE END", config = rules),
            case("no cascading", "x", "Y", config = TextProcConfig(replacements = listOf(Replacement("x", "y"), Replacement("y", "z")))),
            case("duplicate source: first wins", "x", "Y", config = TextProcConfig(replacements = listOf(Replacement("x", "y"), Replacement("X", "z")))),
            case("whole word only", "tehran is far", "Tehran is far", config = rules),
            case("apostrophe blocks inside a word", "don't go", "Don't go", config = rules),
            case("possessive still matches", "don's car", "Donald's car", config = rules),
            case("unicode target", "a cafe latte", "A café latte", config = rules),
            case("unicode source, decomposed input normalised", "so nai\u0308ve", "So naive", config = rules),
            case("decomposed source matches precomposed input", "my résumé is ready", "My CV is ready", config = rules),
            case("decomposed source matches decomposed input", "my re\u0301sume\u0301 is ready", "My CV is ready", config = rules),
            case("duplicate after NFC: first wins", "hi zoë", "Hi Zoë", config = rules),
            case("empty target deletes", "it basically works", "It works", config = rules),
            case("target is literal, not a regex replacement", "sed", "C:\\temp\\$1", config = rules),
        ))
    }

    @Test fun snippets() {
        val cfg = TextProcConfig(
            snippets = listOf(
                Snippet("my email", "max@example.com"),
                Snippet("my signature", "Best,\nMax"),
                Snippet("um snippet", "um, new line"),
                Snippet("my cafe\u0301", "Café Marmalade, 1 Example Road"), // trigger typed with a combining accent
                Snippet("my naïve line", "(precomposed trigger)"),
            ),
        )
        run(listOf(
            case("inline", "Send it to my email please.", "Send it to max@example.com please.", config = cfg),
            case("decomposed trigger matches precomposed speech", "Meet at my café.", "Meet at Café Marmalade, 1 Example Road.", config = cfg),
            case("precomposed trigger matches decomposed speech", "My nai\u0308ve line", "(precomposed trigger)", config = cfg),
            case("whole utterance drops Whisper punctuation", "My signature.", "Best,\nMax", config = cfg),
            case("sentence start keeps the snippet's case", "My email is the best one.", "max@example.com is the best one.", config = cfg),
            case("snippet text is protected from other rules", "Um snippet.", "um, new line", config = cfg),
            case("snippet joins with a space", "My email.", "Contact: max@example.com", before = "Contact:", config = cfg),
            case("trigger must be whole words", "my emailing list", "My emailing list", config = cfg),
            case("private-use characters in input are kept", "hi \uE000 there", "Hi \uE000 there", config = cfg),
            case("placeholder sentinel in input is dropped", "hi\uFDD0 there", "Hi there", config = cfg),
            case("snippet with empty text inserts nothing", "Nothing.", "",
                config = TextProcConfig(snippets = listOf(Snippet("nothing", "")))),
            case("private-use replacement output is not a snippet", "apple logo and my email", "\uF8FF And max@example.com",
                config = cfg.copy(replacements = listOf(Replacement("apple logo", "\uF8FF")))),
        ))
    }

    /**
     * #99: a snippet whose text is only line breaks works like "new line" / "new paragraph" in
     * any language: the space before it and the engine's punctuation after it go, and the next
     * sentence gets its capital.
     */
    @Test fun lineBreakSnippets() {
        val fr = TextProcConfig(
            language = "fr",
            snippets = listOf(Snippet("\u00E0 la ligne", "\n"), Snippet("nouveau paragraphe", "\n\n")),
        )
        val en = TextProcConfig(spokenCommands = false, snippets = listOf(Snippet("line break", " \n ")))
        run(listOf(
            case("fr: punctuated by the engine", "Bonjour. \u00C0 la ligne. Le monde.", "Bonjour\nLe monde.", config = fr),
            case("fr: unpunctuated", "Bonjour \u00E0 la ligne le monde", "Bonjour\nLe monde", config = fr),
            case("fr: between commas", "Bonjour, \u00E0 la ligne, le monde.", "Bonjour,\nLe monde.", config = fr),
            Case("fr: an utterance of its own", listOf("Bonjour.", "\u00C0 la ligne.", "Le monde."), "Bonjour.\nLe monde.", config = fr),
            case("fr: two line breaks are a paragraph", "Bonjour. Nouveau paragraphe. Le monde.", "Bonjour\n\nLe monde.",
                config = fr),
            case("fr: never more than one blank line", "Nouveau paragraphe.", "Bonjour.\n\n", before = "Bonjour.\n\n",
                config = fr),
            case("en: with the commands off, spaces around the break", "Hello. Line break. World.", "Hello\nWorld.",
                config = en),
            case("text with a line break in it is inserted as written", "Thanks. My signature.", "Thanks. Best,\nMax.",
                config = TextProcConfig(snippets = listOf(Snippet("my signature", "Best,\nMax")))),
            case("fr: a mark after a space goes too", "Bonjour à la ligne ! Le monde", "Bonjour\nLe monde", config = fr),
            case("ja: the engine's 。 after the trigger goes, the one before stays",
                "今日は晴れ。改行。明日。", "今日は晴れ。\n明日。",
                config = TextProcConfig(language = "ja", snippets = listOf(Snippet("改行", "\n")))),
            case("zh: a full-width comma after the trigger goes", "你好，换行，世界。",
                "你好，\n世界。",
                config = TextProcConfig(language = "zh", snippets = listOf(Snippet("换行", "\n")))),
            case("a snippet's own period stays before a line break", "Signature new line hello", "Best regards.\nHello",
                config = TextProcConfig(snippets = listOf(Snippet("signature", "Best regards.")))),
            case("a snippet's own period stays before a line-break snippet", "Bonjour. Signature à la ligne le monde.",
                "Bonjour. Cordialement.\nLe monde.",
                config = fr.copy(snippets = fr.snippets + Snippet("signature", "Cordialement."))),
        ))
    }

    /**
     * #214: a snippet whose text already ends in . ! ? (or 。) doesn't get the engine's mark
     * after it too ("Best regards.." before).
     */
    @Test fun snippetEndingInAMark() {
        val cfg = TextProcConfig(snippets = listOf(Snippet("signature", "Best regards."), Snippet("cheers", "Cheers!")))
        val fr = TextProcConfig(
            language = "fr",
            snippets = listOf(Snippet("\u00E0 la ligne", "\n"), Snippet("signature", "Cordialement.")),
        )
        run(listOf(
            case("the engine's period goes", "Signature. Thanks.", "Best regards. Thanks.", config = cfg),
            case("before a line break", "Signature. New line. Thanks.", "Best regards.\nThanks.", config = cfg),
            case("the engine's question mark goes too", "Signature? Thanks.", "Best regards. Thanks.", config = cfg),
            case("a snippet ending in !", "Cheers. See you.", "Cheers! See you.", config = cfg),
            case("at the end of the utterance", "Thanks. Signature.", "Thanks. Best regards.", config = cfg),
            case("fr: before a line-break snippet", "Signature. \u00C0 la ligne. Le monde.", "Cordialement.\nLe monde.",
                config = fr),
            case("fr: a mark after a space", "Merci. Signature ! Au revoir.", "Merci. Cordialement. Au revoir.", config = fr),
            case("ja: the engine's 。 goes", "署名。明日。", "山田より。明日。",
                config = TextProcConfig(language = "ja", snippets = listOf(Snippet("署名", "山田より。")))),
            case("a snippet with no mark keeps the engine's", "Thanks. Email.", "Thanks. max@example.com.",
                config = TextProcConfig(snippets = listOf(Snippet("email", "max@example.com")))),
        ))
    }

    /** #62: triggers in and next to scripts written without spaces. */
    @Test fun cjkTriggers() {
        val ja = TextProcConfig(
            language = "ja",
            lowerCaseLatin = true,
            replacements = listOf(
                Replacement("gh", "github"),
                Replacement("メール", "mail"),
                Replacement("東京", "Tokyo"),
                Replacement("えぬぴーえむ", "npm"),
            ),
            snippets = listOf(Snippet("住所", "1-1 Chiyoda")),
        )
        val fullWidth = TextProcConfig(
            language = "ja",
            replacements = listOf(Replacement("gh", "github"), Replacement("ｇｈ", "GitHub")),
        )
        val zh = TextProcConfig(
            language = "zh",
            replacements = listOf(Replacement("邮件", "email"), Replacement("gh", "github")),
            snippets = listOf(Snippet("我的地址", "1 Example Road")),
        )
        val ko = TextProcConfig(
            language = "ko",
            replacements = listOf(Replacement("메일", "email"), Replacement("gh", "github")),
            snippets = listOf(Snippet("내 주소", "1 Example Road")),
        )
        run(listOf(
            // Japanese: kanji and hiragana match anywhere; a katakana run is one word.
            case("ja: kanji mid-sentence", "私は東京に住んでいます", "私はTokyoに住んでいます。", config = ja),
            case("ja: kanji at the start", "東京は雨", "Tokyoは雨。", config = ja),
            case("ja: kanji at the end", "行き先は東京", "行き先はTokyo。", config = ja),
            case("ja: kanji inside a longer kanji word", "東京都に行く", "Tokyo都に行く。", config = ja),
            case("ja: hiragana mid-sentence", "これはえぬぴーえむです", "これはnpmです。", config = ja),
            case("ja: katakana mid-sentence", "連絡先はメールです", "連絡先はmailです。", config = ja),
            case("ja: katakana at the start", "メールを送る", "mailを送る。", config = ja),
            case("ja: katakana at the end", "連絡先はメール", "連絡先はmail。", config = ja),
            case("ja: katakana not inside a longer katakana word", "メールアドレスを送る", "メールアドレスを送る。", config = ja),
            case("ja: katakana not after katakana, but after a Latin letter", "Eメールとボイスメール", "Emailとボイスメール。",
                config = ja),
            case("ja: katakana after the long-vowel mark is inside a word", "ルーメール", "ルーメール。", config = ja),
            case("ja: snippet mid-sentence", "私の住所は秘密", "私の1-1 Chiyodaは秘密。", config = ja),
            case("ja: snippet alone", "住所", "1-1 Chiyoda", config = ja),
            // Latin next to kana or kanji counts as a whole word.
            case("ja: Latin trigger before kana", "ghのページ", "githubのページ。", config = ja),
            case("ja: Latin trigger after kanji", "詳細はgh", "詳細はgithub。", config = ja),
            case("ja: Latin trigger still not inside a Latin word", "ghostのページ", "ghostのページ。", config = ja),
            case("ja: Latin trigger not before a digit", "gh2のページ", "GH2のページ。", config = ja),
            // Full-width digits and Latin letters are words of their own, not CJK.
            case("ja: Latin trigger not before a full-width digit", "gh２のページ", "gh２のページ。", config = fullWidth),
            case("ja: Latin trigger not after a full-width letter", "ａghのページ", "ａghのページ。", config = fullWidth),
            case("ja: full-width trigger before kana", "ｇｈのページ", "GitHubのページ。", config = fullWidth),
            case("ja: full-width trigger in any case", "ＧＨのページ", "GitHubのページ。", config = fullWidth),
            case("ja: full-width trigger not inside a full-width word", "ｇｈｏｓｔのページ", "ｇｈｏｓｔのページ。",
                config = fullWidth),
            // Chinese.
            case("zh: mid-sentence", "请发邮件给我", "请发email给我", config = zh),
            case("zh: at the start", "邮件已发送", "email已发送", config = zh),
            case("zh: at the end", "我收到了邮件", "我收到了email", config = zh),
            case("zh: snippet mid-sentence", "寄到我的地址吧", "寄到1 Example Road吧", config = zh),
            case("zh: Latin trigger next to Han", "打开gh页面", "打开github页面", config = zh),
            // Korean: words start after a space, particles join the end.
            case("ko: mid-sentence with a particle", "새 메일을 보냈어요", "새 email을 보냈어요", config = ko),
            case("ko: at the start", "메일 보냈어요", "Email 보냈어요", config = ko),
            case("ko: at the end", "새 메일", "새 email", config = ko),
            case("ko: not inside a longer word", "이메일을 보냈어요", "이메일을 보냈어요", config = ko),
            case("ko: not at the start of a longer word", "메일함을 열었어요", "메일함을 열었어요", config = ko),
            case("ko: two particles", "메일에서는 안 보여요", "Email에서는 안 보여요", config = ko),
            case("ko: copula", "그건 메일이에요", "그건 email이에요", config = ko),
            case("ko: particle then more Hangul is a longer word", "메일이야기", "메일이야기", config = ko),
            case("ko: two-word snippet not inside a longer word", "내 주소록을 열어요", "내 주소록을 열어요", config = ko),
            case("ko: two-word snippet", "내 주소로 보내 주세요", "1 Example Road로 보내 주세요", config = ko),
            case("ko: Latin trigger before a particle", "그건 gh에서 봤어요", "그건 github에서 봤어요", config = ko),
            // English is unchanged: a CJK neighbour is a boundary, a Latin one is not.
            case("en: Latin trigger still whole words", "ghost and gh", "Ghost and github",
                config = TextProcConfig(replacements = listOf(Replacement("gh", "github")))),
        ))
    }

    @Test fun joiningAndCapitalisation() = run(listOf(
        Case("two utterances get a space", listOf("Hello there.", "how are you?"), "Hello there. How are you?"),
        Case("mid-sentence join keeps case", listOf("I went to the", "Store."), "I went to the Store."),
        Case("after an ellipsis no capital", listOf("I was thinking...", "maybe not."), "I was thinking... maybe not."),
        Case("after a new line capital", listOf("Hi new line", "there"), "Hi\nThere"),
        case("existing trailing space not doubled", "world", "Hello world", before = "Hello "),
        case("capital after typed sentence", "and more", "Done. And more", before = "Done."),
        case("no capital mid typed sentence", "and more", "so and more", before = "so"),
        case("no space before a closing apostrophe", "’s fine", "It’s fine", before = "It"),
        case("leading punctuation of an utterance is dropped", ", right?", "Okay right?", before = "Okay"),
        case("no space after opening bracket", "maybe", "(maybe", before = "("),
        case("digit first is not capitalised", "3 apples.", "3 apples."),
        case("capitalisation off", "hello. world", "hello. world", config = plain),
        case("capitalisation never lowercases", "NASA said so.", "x NASA said so.", before = "x"),
        case("whitespace and control characters normalised", "  hello\t\u0007 world  ", "Hello world"),
        case("space before punctuation tidied", "Hello , world .", "Hello, world."),
        case(".NET keeps its dot", "I use .NET daily", "I use .NET daily"),
        case(".NET at the start keeps its dot", ".NET is great", ".NET is great"),
        case("accented capital", "élan vital", "Élan vital"),
        case("a comma before .NET stays", "I know C#, .NET and Java.", "I know C#, .NET and Java."),
        case("a comma before a dot-file stays", "the files .env, .gitignore", "The files .env, .gitignore"),
        case("a comma before a full stop goes", "Well, . Then we left,.", "Well. Then we left."),
        case("a comma before a quoted stop goes", "He said \"stop,.\"", "He said \"stop.\""),
        case("non-Latin script passes through", "привет мир", "Привет мир"),
        case("emoji with ZWJ survives", "family 👨\u200D👩\u200D👧 here", "Family 👨\u200D👩\u200D👧 here"),
    ))

    /** #182: Turkish and Azerbaijani capitalise i as İ; every other language as before (I). */
    @Test fun turkishCapitals() {
        val tr = TextProcConfig(language = "tr")
        val az = TextProcConfig(language = "az")
        val ist = listOf(Replacement("ist", "istanbul"))
        run(listOf(
            case("tr: i", "iki elma aldım", "İki elma aldım", config = tr),
            case("tr: dotless ı", "ılık bir gün", "Ilık bir gün", config = tr),
            case("tr: İ stays", "İstanbul güzel", "İstanbul güzel", config = tr),
            case("tr: I stays", "Iğdır uzak", "Iğdır uzak", config = tr),
            case("tr: a BCP-47 tag", "iki", "İki", config = TextProcConfig(language = "tr-TR")),
            case("tr: after a sentence", "itfaiye geldi", "Bitti. İtfaiye geldi", before = "Bitti.", config = tr),
            case("tr: after a line break", "iyi", "Tamam\nİyi", before = "Tamam\n", config = tr),
            case("tr: digits first stay", "iki bin yirmide", "2020'de", config = tr),
            case("tr: mid-sentence no capital", "iki", "ve iki", before = "ve", config = tr),
            case("tr: capitalised replacement", "Ist", "İstanbul", config = tr.copy(replacements = ist)),
            case("tr: all-caps replacement", "geldik IST", "Geldik İSTANBUL", config = tr.copy(replacements = ist)),
            case("az: i", "isti çay", "İsti çay", config = az),
            case("en: i stays I", "iki", "Iki"),
            case("de: i stays I", "iki", "Iki", config = TextProcConfig(language = "de")),
            case("unknown language: i stays I", "iki", "Iki", config = TextProcConfig(language = "")),
            case("en: all-caps replacement", "IST", "ISTANBUL", config = TextProcConfig(replacements = ist)),
        ))
    }

    /**
     * #299: a Turkish trigger matches its own capitals, İ for i and I for ı. Android's regex engine
     * (ICU) folds them differently from the JVM's: TurkishTriggersTest (androidTest) checks it there.
     */
    @Test fun turkishTriggers() {
        fun tr(vararg rules: Pair<String, String>, language: String = "tr") =
            plain.copy(language = language, replacements = rules.map { Replacement(it.first, it.second) })
        run(listOf(
            case("i matches İ", "İmzam geldi", "X geldi", config = tr("imzam" to "X")),
            case("a trigger typed with İ matches i", "bu imzam geldi", "bu X geldi", config = tr("İmzam" to "X")),
            case("ı matches I", "Işık açık", "X açık", config = tr("ışık" to "X")),
            case("ı matches I in capitals", "ŞARKI güzel", "X güzel", config = tr("şarkı" to "X")),
            case("ı doesn't match i", "sinir bozucu", "sinir bozucu", config = tr("sınır" to "X")),
            case("i doesn't match ı", "sınır kapısı", "sınır kapısı", config = tr("sinir" to "X")),
            case("both rules", "Sınır ve sinir", "A ve B", config = tr("sinir" to "B", "sınır" to "A")),
            case("an English word in capitals", "WIFI yok", "X yok", config = tr("wifi" to "X")),
            case("a brand typed with a capital I", "linkedin ve LinkedIn", "X ve X", config = tr("LinkedIn" to "X")),
            case("Azerbaijani", "İsti çay", "X çay", config = tr("isti" to "X", language = "az")),
            case("a snippet", "bu imzam", "bu Ali Veli",
                config = tr().copy(snippets = listOf(Snippet("İmzam", "Ali Veli")))),
            case("regex characters stay literal", "c.i++ ve cxi++", "X ve cxi++", config = tr("c.i++" to "X")),
            case("other languages as before", "IT is", "X is", config = tr("it" to "X", language = "en")),
        ))
    }

    /** #182: only i capitalises differently in Turkish and Azerbaijani; other languages use [Locale.ROOT]. */
    @Test fun caseLocaleOnlyChangesI() {
        for (code in listOf("en", "de", "fr", "lt", "nl", "el", "ru", "ja", "")) {
            assertEquals(java.util.Locale.ROOT, Words.caseLocale(code), code)
        }
        for (code in listOf("tr", "az")) {
            val locale = Words.caseLocale(code)
            val differs = (Char.MIN_VALUE..Char.MAX_VALUE).filter {
                Words.capitalizeFirst(it.toString(), locale) != Words.capitalizeFirst(it.toString())
            }
            assertEquals(listOf('i'), differs, code)
        }
    }

    @Test fun editIsMinimal() {
        val p = TextPipeline(TextProcConfig())
        assertEquals(TextEdit(0, " Two."), p.process("Two.", "One."))
        assertEquals(TextEdit(5, ""), p.process("Scratch that.", "One. Two.", dictated = 9))
        assertEquals(TextEdit(5, ""), p.process("Scratch that.", "One. Two.", dictated = 2000)) // more than before holds
        assertEquals(TextEdit.NONE, p.process("Scratch that.", "One. Two."))
        assertEquals(TextEdit.NONE, p.process("Thank you.", "One.", silent = true))
        assertTrue(TextEdit.NONE.isEmpty)
    }

    @Test fun deterministicAndFast() {
        val p = TextPipeline(
            TextProcConfig(
                spokenPunctuation = true,
                replacements = (1..500).map { Replacement("word$it", "Word$it") },
                snippets = (1..100).map { Snippet("snip $it", "text $it") },
            ),
        )
        val input = "Um, so I think word42 is, uh, fine comma and snip 7 new line scratch that. " +
            "Then we go to the store and buy some milk period question mark word499 done."
        val first = p.process(input, "Earlier text.")
        repeat(2_000) { p.process(input, "Earlier text.") } // warm-up
        // Fastest of several batches: a busy machine (a parallel native build)
        // slows some batches down, but an algorithmic regression slows them all.
        val batch = 1_000
        val perCallMicros = (1..5).minOf {
            val start = System.nanoTime()
            repeat(batch) { assertEquals(first, p.process(input, "Earlier text.")) }
            (System.nanoTime() - start) / batch / 1_000.0
        }
        // ~0.5 ms unloaded, ~1.1 ms at load 15-25 (a sibling's emulator + native build). 5 ms is
        // still invisible next to a decode and still catches an algorithmic blow-up.
        assertTrue(perCallMicros < 5_000.0, "took $perCallMicros µs per utterance")
        println("TextPipeline: $perCallMicros µs per utterance")
    }

    /**
     * #158: [TextPipeline.isPhantom] is true exactly when [TextPipeline.process]'s hallucination
     * filter leaves nothing of the utterance (none of these cases is blanked by a later stage).
     */
    @Test fun isPhantomMatchesProcess() {
        val whisper = TextPipeline(TextProcConfig(recognizer = Recognizer.WHISPER))
        val off = TextPipeline(TextProcConfig(recognizer = Recognizer.WHISPER, phantomFilter = PhantomFilter.OFF))
        data class C(val text: String, val nearSilent: Boolean, val silent: Boolean, val expected: Boolean, val p: TextPipeline = whisper)
        val cases = listOf(
            C("Thank you.", nearSilent = true, silent = true, expected = true),
            C("Thank you.", nearSilent = true, silent = false, expected = false), // ordinary: silent audio only
            C("Thank you.", nearSilent = false, silent = false, expected = false), // said aloud
            C("Thanks for watching!", nearSilent = true, silent = false, expected = true), // distinctive
            C("Hello there. Thank you.", nearSilent = true, silent = true, expected = false), // inside speech
            C("[Music]", nearSilent = false, silent = false, expected = true), // nothing but a sound tag
            C("Thank you.", nearSilent = true, silent = true, expected = false, p = off),
            C("[Music]", nearSilent = false, silent = false, expected = false, p = off),
        )
        for (c in cases) {
            val dropped = c.p.process(c.text, nearSilent = c.nearSilent, silent = c.silent) == TextEdit.NONE
            assertEquals(dropped, c.p.isPhantom(c.text, c.nearSilent, c.silent), "process vs isPhantom: $c")
            assertEquals(c.expected, c.p.isPhantom(c.text, c.nearSilent, c.silent), "$c")
        }
    }

    /**
     * #184: Omnilingual ASR's languages write no capitals, whatever Unicode says. Georgian's
     * Mkhedruli letters are lower case with Mtavruli capitals since Unicode 11, but their title
     * case is themselves, so a sentence start keeps them; Amharic, Burmese and Khmer have no case.
     */
    @Test
    fun `sentence capitalisation leaves caseless scripts and Georgian alone`() {
        for ((language, text) in listOf("ka" to "გამარჯობა მეგობარო", "am" to "ሰላም ነው", "my" to "မင်္ဂလာပါ", "km" to "សួស្តី")) {
            assertEquals(text, TextPipeline(TextProcConfig(language = language)).process(text).insert, language)
        }
    }

    @Test fun spaceBetweenMatchesHowUtterancesJoin() {
        // (before, after, space): what the speak-now sheet shows between its finished words and the next ones (#242).
        val cases = listOf(
            Triple("Hello world.", "Second one", true),
            Triple("です。", "明日も", false),
            Triple("東京", "and it was great", true),
            Triple("Hello", ", and", false),
            Triple("(", "aside", false),
            Triple("Line\n", "next", false),
            Triple("", "Hello", false),
            Triple("Hello", "", false),
        )
        for ((before, after, space) in cases) assertEquals(space, spaceBetween(before, after), "$before|$after")
        // The pipeline's own join puts the same space between two utterances.
        for ((before, after, space) in cases.take(3)) {
            val joined = TextPipeline(TextProcConfig(capitalizeSentences = false)).process(after, before = before).applyTo(before)
            assertEquals(before + (if (space) " " else "") + after, joined, "$before|$after joined")
        }
    }

    @Test
    fun `fillers that are words in the user's other languages are kept`() {
        fun clean(text: String, vararg others: String) =
            TextPipeline(TextProcConfig(otherLanguages = others.toSet())).process(text).insert
        assertEquals("Er ist um acht da.", clean("Er ist um acht da.", "de"))
        assertEquals("Um homem e um cão.", clean("Um homem e um cão.", "pt"))
        assertEquals("Er is er een.", clean("Er is er een.", "fr", "nl"))
        assertEquals("Ah bon?", clean("Ah bon ?", "fr"))
        // The rest of the list still goes, and so do all of them beside a language that has none of these words.
        assertEquals("So I think it works.", clean("So, uh, I think, hmm, it works.", "de"))
        assertEquals("So I think it works.", clean("So, um, I think, er, it works.", "ja"))
        assertEquals("So I think it works.", clean("So, um, I think, er, it works."))
    }

    @Test
    fun `numbers and punctuation words that are words in the user's other languages`() {
        fun check(language: String, others: String, vararg cases: Pair<String, String>) {
            val config = TextProcConfig(
                language = language, otherLanguages = others.split(",").toSet(), spokenPunctuation = true, capitalizeSentences = false,
            )
            for ((said, written) in cases) assertEquals(written, TextPipeline(config).process(said).insert, "$language+$others: $said")
        }
        // The word alone, also next to a word that marks a number but is one there too.
        check(
            "en", "pl,cs,sk",
            "to jest ten człowiek" to "to jest ten człowiek",
            "w ten sposób" to "w ten sposób",
            "ten kilogram, ten euro, android ten jest" to "ten kilogram, ten euro, android ten jest",
            "I saw ten of them" to "I saw ten of them",
            // Clearly English numbers.
            "ten thousand, ten dollars, ten thirty pm, ten percent" to "10,000, \$10, 10:30 pm, 10%",
            "ten pm, ten minutes, ten people, page ten, May ten" to "10 pm, 10 minutes, 10 people, page 10, May 10",
            "ten point five, ten fifteen, twenty ten" to "10.5, 10:15, 2010",
            // Other number words are as before.
            "eleven boxes and twenty five more" to "11 boxes and 25 more",
        )
        check("en", "sv,da", "jag såg eleven igår" to "jag såg eleven igår", "eleven euros, ten boxes" to "€11, 10 boxes", "en lång period" to "en lång period", "wait comma please" to "wait, please")
        check("en", "fr", "six cent personnes, six euros" to "six cent personnes, six euros", "six percent, six pm" to "6%, 6 pm", "le colon" to "le colon")
        check("en", "nl", "de heer ten hove" to "de heer ten hove", "ten kilos" to "10 kilos")
        check("en", "it", "wait comma please" to "wait, please", "il colon" to "il colon", "the end period" to "the end.")
        check("en", "ja", "ten boxes comma eleven" to "10 boxes, 11")
        check(
            "tr", "en,fi",
            "the book on the table, on time" to "the book on the table, on time",
            "ellie is here" to "ellie is here",
            "on iki, on bin, yüzde on, on gün, on kişi, on lira, saat on" to "12, 10.000, %10, 10 gün, 10 kişi, 10 lira, saat 10",
            "yirmi kutu" to "20 kutu",
        )
        check("tr", "de", "on kutu" to "10 kutu")
    }
}
