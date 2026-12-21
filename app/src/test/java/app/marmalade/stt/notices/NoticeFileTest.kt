package app.marmalade.stt.notices

import java.time.LocalDate
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [NoticeFile]: parsing, the per-notice rules, the filters, the language fallback and [NoticeLinks]. */
class NoticeFileTest {

    private val sample = javaClass.getResource("/notices/v1-sample.json")!!.readText()

    private fun one(fields: String) = """{"format": 1, "notices": [{$fields}]}"""
    private val base = """"id": "a", "title": {"en": "T"}, "body": {"en": "B"}"""

    private val context = NoticeContext(
        today = LocalDate.parse("2026-12-15"),
        versionCode = 10020050,
        flavor = "fdroid",
        isInstalled = { it == "parakeet-tdt-0.6b-v3" },
    )

    @Test
    fun theSampleFileParses() {
        val notices = NoticeFile.parse(sample)!!
        assertEquals(listOf("test-info", "test-important", "test-refused-link"), notices.map { it.id })
        val info = notices[0]
        assertFalse(info.important)
        assertEquals(LocalDate.parse("2026-12-01"), info.from)
        assertEquals(LocalDate.parse("2027-01-31"), info.until)
        assertEquals(10020040L, info.minVersionCode)
        assertEquals(10029999L, info.maxVersionCode)
        assertEquals(setOf("fdroid", "play"), info.flavors)
        assertNull(info.requiresInstalled)
        assertEquals("Read more", info.link!!.label["en"])
        assertTrue(notices[1].important)
        assertEquals(listOf("parakeet-tdt-0.6b-v3"), notices[1].requiresInstalled)
        // A download link is dropped; the notice stays.
        assertNull(notices[2].link)
        assertEquals("The link goes, the notice stays.", notices[2].body["en"])
    }

    @Test
    fun theWholeFileIsIgnoredWhenItIsNotFormatOne() {
        for (text in listOf(
            "",
            "not json",
            "[]",
            "\"format\"",
            """{"notices": []}""",
            """{"format": 2, "notices": []}""",
            """{"format": "1", "notices": []}""",
            """{"format": 1.5, "notices": []}""",
            """{"format": 1}""",
            """{"format": 1, "notices": {}}""",
            sample.replace("\"format\": 1", "\"format\": 2"),
        )) {
            assertNull(text, NoticeFile.parse(text))
        }
        assertEquals(emptyList<Notice>(), NoticeFile.parse("""{"format": 1, "notices": []}"""))
    }

    @Test
    fun aNoticeThatBreaksARuleIsDroppedAlone() {
        val broken = listOf(
            """"title": {"en": "T"}, "body": {"en": "B"}""", // no id
            """"id": " ", "title": {"en": "T"}, "body": {"en": "B"}""",
            """"id": 5, "title": {"en": "T"}, "body": {"en": "B"}""",
            """"id": "a", "body": {"en": "B"}""",
            """"id": "a", "title": {"de": "T"}, "body": {"en": "B"}""",
            """"id": "a", "title": {"en": "T"}, "body": {"de": "B"}""",
            """"id": "a", "title": {"en": ""}, "body": {"en": "B"}""",
            """"id": "a", "title": {"en": 1}, "body": {"en": "B"}""",
            """"id": "a", "title": "T", "body": {"en": "B"}""",
            """$base, "level": "urgent"""",
            """$base, "from": "2026-13-01"""",
            """$base, "until": "1 Dec 2026"""",
            """$base, "until": "2026-12-01T00:00:00Z"""",
            """$base, "minVersionCode": "10020040"""",
            """$base, "maxVersionCode": 1.5""",
            """$base, "flavors": "fdroid"""",
            """$base, "flavors": [1]""",
            """$base, "requiresInstalled": "x"""",
            """"id": "a b", "title": {"en": "T"}, "body": {"en": "B"}""",
            """"id": "../a", "title": {"en": "T"}, "body": {"en": "B"}""",
            """"id": "${"x".repeat(NoticeFile.MAX_ID_CHARS + 1)}", "title": {"en": "T"}, "body": {"en": "B"}""",
            """"id": "a", "title": {"en": "${"x".repeat(NoticeFile.MAX_TITLE_CHARS + 1)}"}, "body": {"en": "B"}""",
            """"id": "a", "title": {${(1..NoticeFile.MAX_LANGUAGES).joinToString { "\"l$it\": \"T\"" }}, "en": "T"}, "body": {"en": "B"}""",
        )
        for (fields in broken) {
            val text = """{"format": 1, "notices": [{$fields}, {"id": "ok", "title": {"en": "T"}, "body": {"en": "B"}}]}"""
            assertEquals(fields, listOf("ok"), NoticeFile.parse(text)!!.map { it.id })
        }
    }

    @Test
    fun aBodyOverFiveHundredCharactersInAnyLanguageDropsTheNotice() {
        val ok = "x".repeat(NoticeFile.MAX_BODY_CHARS)
        assertEquals(1, NoticeFile.parse(one(""""id": "a", "title": {"en": "T"}, "body": {"en": "$ok"}"""))!!.size)
        assertEquals(0, NoticeFile.parse(one(""""id": "a", "title": {"en": "T"}, "body": {"en": "B", "de": "${ok}x"}"""))!!.size)
    }

    @Test
    fun theCapsHoldAtTheirLimits() {
        val id = "a".repeat(NoticeFile.MAX_ID_CHARS)
        val title = "t".repeat(NoticeFile.MAX_TITLE_CHARS)
        val label = "l".repeat(NoticeFile.MAX_LABEL_CHARS)
        val langs = (1 until NoticeFile.MAX_LANGUAGES).joinToString { "\"l$it\": \"T\"" }
        val n = NoticeFile.parse(
            one(""""id": "$id", "title": {$langs, "en": "$title"}, "body": {"en": "B"},
                "link": {"label": {"en": "$label"}, "url": "https://github.com/maxwhipw/x"}"""),
        )!!.single()
        assertEquals(id, n.id)
        assertEquals(NoticeFile.MAX_LANGUAGES, n.title.size)
        assertEquals(label, n.link!!.label["en"])
        assertEquals("a-b_c.1", NoticeFile.parse(one(""""id": "a-b_c.1", "title": {"en": "T"}, "body": {"en": "B"}"""))!!.single().id)
    }

    @Test
    fun onlyTheFirstTwentyNoticesCount() {
        val many = (1..NoticeFile.MAX_NOTICES + 5).joinToString { """{"id": "n$it", "title": {"en": "T"}, "body": {"en": "B"}}""" }
        val ids = NoticeFile.parse("""{"format": 1, "notices": [$many]}""")!!.map { it.id }
        assertEquals((1..NoticeFile.MAX_NOTICES).map { "n$it" }, ids)
    }

    @Test
    fun aDeeplyNestedFileIsIgnoredBeforeTheParserRecurses() {
        // ~30,000 levels in under 64 KB: kotlinx's tree reader would overflow the stack on this.
        val deep = """{"format": 1, "notices": [""" + "[".repeat(30_000) + "]".repeat(30_000) + "]}"
        assertTrue(deep.length < NoticeFile.MAX_BYTES)
        assertNull(NoticeFile.parse(deep))
        // Just past the limit: ignored; at the limit: parsed.
        fun nested(levels: Int) = """{"format": 1, "notices": [{$base, "x": """ + "[".repeat(levels) + "]".repeat(levels) + "}]}"
        assertNull(NoticeFile.parse(nested(NoticeFile.MAX_DEPTH - 2)))
        assertEquals(1, NoticeFile.parse(nested(NoticeFile.MAX_DEPTH - 3))!!.size)
    }

    @Test
    fun bracketsInsideStringsDontCount() {
        val brackets = "[{".repeat(100)
        val n = NoticeFile.parse(one(""""id": "a", "title": {"en": "T"}, "body": {"en": "\\\"$brackets\\"}"""))
        assertEquals(1, n!!.size)
        assertTrue(NoticeFile.shallow(""""\\" [""" + "[".repeat(15) + """ "]]]]]]]]]]]]]]]]]]]]" """))
        assertFalse(NoticeFile.shallow(""""\"" """ + "[".repeat(17)))
    }

    @Test
    fun aMalformedLinkDropsOnlyTheLink() {
        for (link in listOf(
            """"link": "https://github.com/maxwhipw/x"""",
            """"link": ["https://github.com/maxwhipw/x"]""",
            """"link": {"url": "https://github.com/maxwhipw/x"}""",
            """"link": {"url": 5, "label": {"en": "L"}}""",
            """"link": {"url": "https://github.com/maxwhipw/x", "label": "L"}""",
            """"link": {"url": "https://github.com/maxwhipw/x", "label": {"en": " "}}""",
            """"link": {"url": "https://github.com/maxwhipw/x", "label": {"de": "L"}}""",
            """"link": {"url": "https://github.com/maxwhipw/x", "label": {"en": "${"l".repeat(NoticeFile.MAX_LABEL_CHARS + 1)}"}}""",
        )) {
            val n = NoticeFile.parse(one("$base, $link"))!!.single()
            assertNull(link, n.link)
        }
    }

    @Test
    fun aRepeatedIdKeepsTheFirst() {
        val text = """{"format": 1, "notices": [{"id": "a", "title": {"en": "1"}, "body": {"en": "B"}},
            {"id": "a", "title": {"en": "2"}, "body": {"en": "B"}}]}"""
        assertEquals(listOf("1"), NoticeFile.parse(text)!!.map { it.title["en"] })
    }

    @Test
    fun unknownAndNullFieldsAreIgnored() {
        val n = NoticeFile.parse(one("""$base, "level": null, "from": null, "flavors": null, "extra": {"x": 1}, "link": null"""))!!.single()
        assertFalse(n.important)
        assertNull(n.from)
        assertNull(n.flavors)
        assertNull(n.link)
    }

    @Test
    fun datesAndVersionCodesAreInclusive() {
        // 1.2.4 to 1.2.9, as base codes (ABI digit 0).
        val n = NoticeFile.parse(
            one("""$base, "from": "2026-12-01", "until": "2026-12-31", "minVersionCode": 10020040, "maxVersionCode": 10020090"""),
        )!!.single()
        fun at(day: String, version: Long) = NoticeFile.applies(n, context.copy(today = LocalDate.parse(day), versionCode = version))
        assertTrue(at("2026-12-01", 10020040))
        assertTrue(at("2026-12-31", 10020090))
        assertFalse(at("2026-11-30", 10020050))
        assertFalse(at("2027-01-01", 10020050))
        assertFalse(at("2026-12-15", 10020030))
        assertFalse(at("2026-12-15", 10020100))
    }

    @Test
    fun versionCodesCompareWithoutTheAbiDigit() {
        // BuildConfig on the phone has the base code (…0); the notice names 1.2.4 by its arm64 code (…3, #145's digits).
        val n = NoticeFile.parse(one("""$base, "minVersionCode": 10020043, "maxVersionCode": 10020043"""))!!.single()
        assertTrue(NoticeFile.applies(n, context.copy(versionCode = 10020040)))
        assertTrue(NoticeFile.applies(n, context.copy(versionCode = 10020044)))
        assertFalse(NoticeFile.applies(n, context.copy(versionCode = 10020030)))
        assertFalse(NoticeFile.applies(n, context.copy(versionCode = 10020050)))
    }

    @Test
    fun flavorsAndInstalledEnginesFilter() {
        val n = NoticeFile.parse(one("""$base, "flavors": ["play"], "requiresInstalled": ["x", "y"]"""))!!.single()
        assertFalse(NoticeFile.applies(n, context.copy(flavor = "fdroid", isInstalled = { true })))
        assertFalse(NoticeFile.applies(n, context.copy(flavor = "play", isInstalled = { false })))
        assertTrue(NoticeFile.applies(n, context.copy(flavor = "play", isInstalled = { it == "y" })))
        // No filters: shown everywhere.
        assertTrue(NoticeFile.applies(NoticeFile.parse(one(base))!!.single(), context.copy(isInstalled = { false })))
    }

    @Test
    fun pickShowsImportantFirstAndSkipsDismissed() {
        val notices = NoticeFile.parse(sample)!!
        assertEquals("test-important", NoticeFile.pick(notices, context, emptySet())!!.id)
        assertEquals("test-info", NoticeFile.pick(notices, context, setOf("test-important"))!!.id)
        // Engine not installed: the important one doesn't apply.
        assertEquals("test-info", NoticeFile.pick(notices, context.copy(isInstalled = { false }), emptySet())!!.id)
        assertEquals("test-refused-link", NoticeFile.pick(notices, context, setOf("test-important", "test-info"))!!.id)
        assertNull(NoticeFile.pick(notices, context, notices.map { it.id }.toSet()))
    }

    @Test
    fun languageFallsBackFromTheTagToTheLanguageToEnglish() {
        val title = NoticeFile.parse(sample)!![0].title
        assertEquals("Título de teste", NoticeFile.localized(title, Locale.forLanguageTag("pt-BR")))
        assertEquals("Título (pt)", NoticeFile.localized(title, Locale.forLanguageTag("pt-PT")))
        assertEquals("测试标题", NoticeFile.localized(title, Locale.forLanguageTag("zh-CN")))
        assertEquals("Test title", NoticeFile.localized(title, Locale.forLanguageTag("zh-TW")))
        assertEquals("Test title", NoticeFile.localized(title, Locale.GERMAN))
        assertEquals("x", NoticeFile.localized(mapOf("en" to "e", "PT-br" to "x"), Locale.forLanguageTag("pt-BR")))
        assertEquals("p", NoticeFile.localized(mapOf("en" to "e", "pt" to "p"), Locale.forLanguageTag("pt-BR")))
        assertEquals("h", NoticeFile.localized(mapOf("en" to "e", "he" to "h"), Locale("iw", "IL")))
        assertEquals("i", NoticeFile.localized(mapOf("en" to "e", "id" to "i"), Locale("in")))
        // Language-region before the language alone.
        val zh = mapOf("en" to "e", "zh" to "z", "zh-CN" to "cn", "pt" to "p", "pt-BR" to "br")
        assertEquals("cn", NoticeFile.localized(zh, Locale.forLanguageTag("zh-Hans-CN")))
        assertEquals("z", NoticeFile.localized(zh, Locale.forLanguageTag("zh-Hant-TW")))
        assertEquals("br", NoticeFile.localized(zh, Locale.forLanguageTag("pt-BR-u-mu-celsius")))
        assertEquals("x", NoticeFile.localized(zh + ("pt-BR-u-mu-celsius" to "x"), Locale.forLanguageTag("pt-BR-u-mu-celsius")))
        assertEquals("il", NoticeFile.localized(mapOf("en" to "e", "he" to "h", "he-IL" to "il"), Locale("iw", "IL")))
    }

    @Test
    fun linksGoOnlyToTheProjectOnGithubAndNeverToADownload() {
        for (url in listOf(
            "https://github.com/maxwhipw/marmalade-stt-android",
            "https://github.com/maxwhipw/marmalade-stt-android/issues/1",
            "https://github.com/maxwhipw/marmalade-stt-android/releases/tag/v1.2.4",
            "https://GitHub.com/maxwhipw/x#z",
            "https://github.com/maxwhipw/x#@evil.example",
            "https://github.com:443/maxwhipw/x",
            "https://maxwhipw.github.io/marmalade-stt-android/",
            "https://maxwhipw.github.io/marmalade-stt-android/news.html",
        )) {
            assertTrue(url, NoticeLinks.allowed(url))
        }
        for (url in listOf(
            "http://github.com/maxwhipw/x",
            "https://github.com/someone/x",
            "https://github.com/maxwhipwx/x",
            "https://github.com/",
            "https://evil.example/maxwhipw/x",
            "https://github.com.evil.example/maxwhipw/x",
            "https://raw.githubusercontent.com/maxwhipw/x/main/a.txt",
            "https://maxwhipw.github.io/other-site/",
            "https://maxwhipw.github.io/marmalade-stt-android/app.apk",
            "https://someone.github.io/marmalade-stt-android/",
            "https://user@github.com/maxwhipw/x",
            "https://github.com:8443/maxwhipw/x",
            "https://github.com/maxwhipw/x/app.apk",
            "https://github.com/maxwhipw/x/APP.APK",
            "https://github.com/maxwhipw/x/app%2Eapk",
            "https://github.com/maxwhipw/x/releases/download/v1/notes.txt",
            "https://github.com/maxwhipw/x/Releases/Download/v1/a.zip",
            "https://github.com/maxwhipw/x/releases/latest/download/app.apks",
            "https://github.com/maxwhipw/x/releases/latest/download/notes.zip",
            "https://github.com/maxwhipw/x/releases/download/v1/asset",
            "https://github.com/maxwhipw/x/releases/latest/download/asset",
            "https://github.com/maxwhipw/x/app.apk/",
            "https://github.com/maxwhipw/x/app.apks",
            "https://github.com/maxwhipw/x/archive/refs/tags/v1.zip",
            "https://github.com/maxwhipw/x/archive/main.tar.gz",
            "https://github.com/maxwhipw/x/raw/main/app.bin",
            "https://github.com/maxwhipw/x/blob/main/a.txt/../../raw/main/b",
            // Query strings: ?raw=true turns a page into its raw file.
            "https://github.com/maxwhipw/x/blob/main/app.bin?raw=true",
            "https://github.com/maxwhipw/x?y=1#z",
            "https://github.com/maxwhipw/x?",
            "https://github.com/maxwhipw/x/zipball/main",
            "https://github.com/maxwhipw/x/tarball/v1",
            "https://github.com/maxwhipw/x/a.xapk",
            "https://github.com/maxwhipw/x/a.APKM",
            // The website: pages only.
            "https://maxwhipw.github.io/marmalade-stt-android/app.bin",
            "https://maxwhipw.github.io/marmalade-stt-android/img/logo.png",
            "https://maxwhipw.github.io/marmalade-stt-android",
            // Already refused before round 2, now tested.
            "https://github.com/maxwhipw%2F..%2Fsomeone/x",
            "https://github.com/maxwhipw/x%2Freleases%2Fdownload%2Fv1%2Fa",
            "https://ｇｉｔｈｕｂ.com/maxwhipw/x",
            "https://xn--gthub-cta.com/maxwhipw/x",
            "https:/github.com/maxwhipw/x",
            "https:github.com/maxwhipw/x",
            "https://evil.example#@github.com/maxwhipw/x",
            "https://evil.example\\@github.com/maxwhipw/x",
            "https://github.com/maxwhipw/../someone/x",
            "https://github.com/maxwhipw/%2e%2e/someone/x",
            "https://github.com/maxwhipw/x\\..\\..\\someone",
            "intent://github.com/maxwhipw/x",
            "javascript:alert(1)",
            "not a url",
            "",
        )) {
            assertFalse(url, NoticeLinks.allowed(url))
        }
    }

    @Test
    fun idsListsEveryStringIdUsableOrNot() {
        val text = """{"format": 1, "notices": [{"id": "a", "title": {"en": "T"}, "body": {"en": "B"}},
            {"id": " broken ", "level": "urgent"}, {"id": 5}, {"title": {"en": "no id"}}, "not an object"]}"""
        assertEquals(setOf("a", "broken"), NoticeFile.ids(text))
        assertEquals(emptySet<String>(), NoticeFile.ids("not json"))
        assertEquals(emptySet<String>(), NoticeFile.ids("""{"format": 1, "notices": [""" + "[".repeat(100) + "]".repeat(100) + "]}"))
    }

    @Test
    fun aRefusedLinkLeavesTheNotice() {
        val n = NoticeFile.parse(one("""$base, "link": {"label": {"en": "Get"}, "url": "https://github.com/maxwhipw/x/a.apk"}"""))
        assertNotNull(n!!.single())
        assertNull(n.single().link)
    }
}
