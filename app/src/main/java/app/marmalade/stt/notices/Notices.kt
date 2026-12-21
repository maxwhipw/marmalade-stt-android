package app.marmalade.stt.notices

import java.net.URI
import java.time.LocalDate
import java.util.Locale
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull

// -----------------------------------------------------------------------------
// The notices file, format 1 (#190): parse, check and pick, all on the device.
// The schema is shared with marmalade-tts-android (its #244); the agreed table
// is in docs/ARCHITECTURE.md "In-app notices". The request carries nothing, so
// every filter runs here.
// Pure Kotlin: no Android, so the unit tests cover it all.
// -----------------------------------------------------------------------------

/** One notice from the file, checked against every rule of [NoticeFile.parse]. */
data class Notice(
    val id: String,
    val important: Boolean,
    val from: LocalDate?,
    val until: LocalDate?,
    val minVersionCode: Long?,
    val maxVersionCode: Long?,
    /** Null: every flavor. */
    val flavors: Set<String>?,
    /** Null: shown whatever is installed; else only while one of these engine ids is. */
    val requiresInstalled: List<String>?,
    val title: Map<String, String>,
    val body: Map<String, String>,
    /** Null when the file had none, or it was malformed or refused ([NoticeLinks.allowed]). */
    val link: NoticeLink?,
)

data class NoticeLink(val label: Map<String, String>, val url: String)

/** What the device knows that a notice may filter on. */
data class NoticeContext(
    /** Today in UTC: the file's dates are UTC. */
    val today: LocalDate,
    /** BuildConfig.VERSION_CODE: the base code, its ABI digit 0. */
    val versionCode: Long,
    val flavor: String,
    val isInstalled: (engineId: String) -> Boolean,
)

object NoticeFile {
    const val FORMAT = 1

    /** A bigger file is ignored whole, and the fetch stops reading past it. */
    const val MAX_BYTES = 64 * 1024

    /**
     * Arrays and objects nest at most this deep (the real format needs 5: the
     * root, `notices`, a notice, its `link`, the link's `label`), or
     * the file is ignored before the JSON parser sees it: its tree reader
     * recurses, and a 64 KB file of `[[[[…` overflows the stack.
     */
    const val MAX_DEPTH = 16

    /** Only the first notices count. */
    const val MAX_NOTICES = 20

    const val MAX_ID_CHARS = 64
    const val MAX_TITLE_CHARS = 120
    const val MAX_BODY_CHARS = 500
    const val MAX_LABEL_CHARS = 40

    /** Languages in one title, body or label. */
    const val MAX_LANGUAGES = 40

    private val ID = Regex("""[A-Za-z0-9][A-Za-z0-9._-]*""")

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * The usable notices in [text], in file order, or null when the whole file
     * is ignored: nested deeper than [MAX_DEPTH], not JSON, not an object,
     * `format` not 1, no `notices` array. Only the first [MAX_NOTICES] entries
     * count. A notice that breaks a rule (an id that is missing, repeated,
     * longer than [MAX_ID_CHARS] or not letters, digits and `._-`; no English
     * title or body; a title, body or language list over its cap; a field of
     * the wrong type) is dropped alone. A link that is malformed, over
     * [MAX_LABEL_CHARS] or refused drops only the link. Unknown fields are
     * ignored everywhere, and a null field counts as missing.
     */
    fun parse(text: String): List<Notice>? {
        if (!shallow(text)) return null
        val root = try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (e: IllegalArgumentException) { // SerializationException is one
            null
        } ?: return null
        if ((root["format"] as? JsonPrimitive)?.takeUnless { it.isString }?.longOrNull != FORMAT.toLong()) return null
        val list = root["notices"] as? JsonArray ?: return null
        val seen = mutableSetOf<String>()
        return list.take(MAX_NOTICES).mapNotNull { (it as? JsonObject)?.let(::notice) }.filter { seen.add(it.id) }
    }

    /**
     * Every string `id` in [text]'s `notices` array, usable or not (all of
     * them, past [MAX_NOTICES] too): the dismissals to keep when this file is
     * stored, so a notice broken for one fetch (a typo, a long translation)
     * keeps its dismissal. Empty when the file itself is ignored.
     */
    fun ids(text: String): Set<String> {
        if (!shallow(text)) return emptySet()
        val root = try {
            json.parseToJsonElement(text) as? JsonObject
        } catch (e: IllegalArgumentException) {
            null
        }
        val list = root?.get("notices") as? JsonArray ?: return emptySet()
        return list.mapNotNull { n ->
            ((n as? JsonObject)?.get("id") as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
        }.toSet()
    }

    /**
     * Whether [text]'s brackets nest at most [MAX_DEPTH] deep, counting only
     * those outside strings (a backslash escapes the next character inside one).
     */
    internal fun shallow(text: String): Boolean {
        var depth = 0
        var inString = false
        var escaped = false
        for (c in text) {
            when {
                escaped -> escaped = false
                inString -> when (c) {
                    '\\' -> escaped = true
                    '"' -> inString = false
                }
                c == '"' -> inString = true
                c == '[' || c == '{' -> if (++depth > MAX_DEPTH) return false
                c == ']' || c == '}' -> depth--
            }
        }
        return true
    }

    private fun notice(o: JsonObject): Notice? = try {
        val id = o.string("id")?.trim()?.takeIf { it.length <= MAX_ID_CHARS && ID.matches(it) } ?: throw Invalid()
        val title = o.texts("title", MAX_TITLE_CHARS) ?: throw Invalid()
        val body = o.texts("body", MAX_BODY_CHARS) ?: throw Invalid()
        if ("en" !in title || "en" !in body) throw Invalid()
        Notice(
            id = id,
            important = when (o.string("level") ?: "info") {
                "important" -> true
                "info" -> false
                else -> throw Invalid()
            },
            from = o.date("from"),
            until = o.date("until"),
            minVersionCode = o.long("minVersionCode"),
            maxVersionCode = o.long("maxVersionCode"),
            flavors = o.strings("flavors")?.toSet(),
            requiresInstalled = o.strings("requiresInstalled"),
            title = title,
            body = body,
            link = link(o["link"]),
        )
    } catch (e: Invalid) {
        null
    }

    /** The link, or null: none, malformed (any wrong field), a label over its cap, or not [NoticeLinks.allowed]. */
    private fun link(element: Any?): NoticeLink? = try {
        val l = element as? JsonObject
        val url = l?.string("url")
        val label = l?.texts("label", MAX_LABEL_CHARS)
        if (url != null && label != null && "en" in label && NoticeLinks.allowed(url)) NoticeLink(label, url) else null
    } catch (e: Invalid) {
        null
    }

    /**
     * The notice to show, or null: the first [important][Notice.important]
     * one that [applies] and isn't [dismissed], else the first such one.
     */
    fun pick(notices: List<Notice>, context: NoticeContext, dismissed: Set<String>): Notice? {
        val candidates = notices.filter { it.id !in dismissed && applies(it, context) }
        return candidates.firstOrNull { it.important } ?: candidates.firstOrNull()
    }

    /**
     * Every filter of [n] holds on this device today. Dates and version codes
     * are inclusive. Version codes compare without their last digit, the ABI
     * (BuildConfig has the base code, digit 0; a published APK adds 1–4), so
     * any code of a release, base or per-ABI, names that release.
     */
    fun applies(n: Notice, c: NoticeContext): Boolean {
        val release = c.versionCode / 10
        return (n.from == null || !c.today.isBefore(n.from)) &&
            (n.until == null || !c.today.isAfter(n.until)) &&
            (n.minVersionCode == null || release >= n.minVersionCode / 10) &&
            (n.maxVersionCode == null || release <= n.maxVersionCode / 10) &&
            (n.flavors == null || c.flavor in n.flavors) &&
            (n.requiresInstalled == null || n.requiresInstalled.any(c.isInstalled))
    }

    /**
     * [texts]' text for [locale]: the exact tag (`pt-BR-u-mu-celsius`), then
     * language-region (`pt-BR`; `zh-Hans-CN` → `zh-CN`), then the language
     * (`pt`), then English. Tags compare without case. Every checked notice
     * has English, so this never comes back empty for one.
     */
    fun localized(texts: Map<String, String>, locale: Locale): String {
        fun get(tag: String) = texts.entries.firstOrNull { it.key.equals(tag, ignoreCase = true) }?.value
        val tag = locale.toLanguageTag()
        // The tag's language, not Locale.language: Android still says "iw" and "in" for Hebrew and Indonesian.
        val language = tag.substringBefore('-')
        val region = locale.country.takeIf { it.isNotEmpty() }?.let { get("$language-$it") }
        return get(tag) ?: region ?: get(language) ?: texts.getValue("en")
    }

    /** A notice breaks a rule: it is dropped (or, inside a link, the link is). */
    private class Invalid : Exception()

    private fun JsonObject.string(key: String): String? = when (val v = this[key]) {
        null, JsonNull -> null
        is JsonPrimitive -> if (v.isString) v.content else throw Invalid()
        else -> throw Invalid()
    }

    private fun JsonObject.long(key: String): Long? = when (val v = this[key]) {
        null, JsonNull -> null
        is JsonPrimitive -> v.takeUnless { it.isString }?.longOrNull ?: throw Invalid()
        else -> throw Invalid()
    }

    private fun JsonObject.date(key: String): LocalDate? = string(key)?.let {
        try {
            // ISO YYYY-MM-DD only; LocalDate.parse also takes +YYYYYY years, which no file needs.
            if (!Regex("""\d{4}-\d{2}-\d{2}""").matches(it)) throw Invalid()
            LocalDate.parse(it)
        } catch (e: java.time.format.DateTimeParseException) {
            throw Invalid()
        }
    }

    private fun JsonObject.strings(key: String): List<String>? = when (val v = this[key]) {
        null, JsonNull -> null
        is JsonArray -> v.map { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: throw Invalid() }
        else -> throw Invalid()
    }

    /** A `{"en": "…", "pt-BR": "…"}` object of at most [MAX_LANGUAGES] non-blank plain strings of at most [maxChars]. */
    private fun JsonObject.texts(key: String, maxChars: Int): Map<String, String>? = when (val v = this[key]) {
        null, JsonNull -> null
        is JsonObject -> {
            if (v.size > MAX_LANGUAGES) throw Invalid()
            v.mapValues { (_, t) ->
                (t as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()
                    ?.takeIf { it.isNotEmpty() && it.length <= maxChars } ?: throw Invalid()
            }
        }
        else -> throw Invalid()
    }
}

/**
 * Where a notice's link may go: https on github.com under the project's
 * account, or the project website (GitHub Pages, the F-Droid recipe's
 * WebSite: only pages, a path ending in `/` or `.html`). Never a download,
 * so a notice can't act as an update channel (F-Droid's inclusion policy):
 * refused are any query string (`?raw=true` turns a GitHub page into its raw
 * file; a fragment is fine), a segment ending in `.apk`, `.apks`, `.xapk` or
 * `.apkm`, a `download` segment anywhere after a `releases` one
 * (`/releases/download/…`, `/releases/latest/download/…`), and any
 * `archive`, `raw`, `zipball` or `tarball` segment. A refused link drops the
 * link, not the notice.
 */
object NoticeLinks {
    /** Host → the path prefix links on it must start with. */
    private const val PAGES_HOST = "maxwhipw.github.io"
    private val HOSTS = mapOf("github.com" to "/maxwhipw/", PAGES_HOST to "/marmalade-stt-android/")
    private val PACKAGE_ENDINGS = listOf(".apk", ".apks", ".xapk", ".apkm")
    private val DOWNLOAD_SEGMENTS = setOf("archive", "raw", "zipball", "tarball")

    fun allowed(url: String): Boolean {
        val uri = try {
            URI(url)
        } catch (e: java.net.URISyntaxException) {
            return false
        }
        val host = uri.host?.lowercase(Locale.ROOT) ?: return false
        val prefix = HOSTS[host] ?: return false
        // getPath() is decoded, so %2E%61pk is caught as .apk.
        val path = uri.path ?: return false
        val segments = path.lowercase(Locale.ROOT).split('/')
        val releases = segments.indexOf("releases")
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.rawUserInfo == null &&
            uri.rawQuery == null &&
            (uri.port == -1 || uri.port == 443) &&
            path.startsWith(prefix) &&
            (host != PAGES_HOST || path.endsWith("/") || path.lowercase(Locale.ROOT).endsWith(".html")) &&
            // A browser resolves . and .. (and reads \ as /) before it loads the page.
            segments.none { it == "." || it == ".." } &&
            '\\' !in path &&
            segments.none { seg -> PACKAGE_ENDINGS.any { seg.endsWith(it) } || seg in DOWNLOAD_SEGMENTS } &&
            (releases < 0 || "download" !in segments.drop(releases + 1))
    }
}
