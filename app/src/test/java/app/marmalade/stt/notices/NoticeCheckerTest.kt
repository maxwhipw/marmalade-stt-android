package app.marmalade.stt.notices

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import app.marmalade.stt.data.TestDataStores
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * [NoticeChecker]: off means no request at all, one attempt per day, every
 * failure silent and counted, and what each answer does to the stored file.
 */
class NoticeCheckerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @get:Rule
    val stores = TestDataStores()

    private val settings by lazy {
        NoticeSettings(stores.open(File(tmp.root, "n.preferences_pb")))
    }

    private val good = """{"format": 1, "notices": [{"id": "a", "title": {"en": "T"}, "body": {"en": "B"}}]}"""
    private var now = 1_000_000_000_000L
    private var requests = 0

    /** What the next requests get: a status and a body, or an exception. */
    private var answer: () -> Pair<Int, String> = { 200 to good }

    private fun fetcher() = NoticeFetcher({
        requests++
        object : HttpURLConnection(URL(it)) {
            override fun connect() = Unit
            override fun disconnect() = Unit
            override fun usingProxy() = false
            override fun getResponseCode() = answer().first
            override fun getInputStream(): InputStream = ByteArrayInputStream(answer().second.toByteArray())
        }
    })

    private fun checker(featureOn: Boolean = true) = NoticeChecker(
        settings = settings,
        fetcher = fetcher(),
        clock = { now },
        io = Dispatchers.IO,
        featureOn = featureOn,
    )

    @Test
    fun offByDefaultMeansNoRequest() = runBlocking {
        assertFalse(NoticeSettings.DEFAULT_ENABLED)
        val prefs = settings.current()
        assertFalse(prefs.enabled)
        assertFalse(prefs.answered)
        repeat(3) {
            assertFalse(checker().checkIfDue())
            now += NoticeChecker.INTERVAL_MS
        }
        assertEquals(0, requests)
        assertNull(settings.current().lastCheckMs)
    }

    @Test
    fun switchedOffMeansNoRequest() = runBlocking {
        settings.setEnabled(true)
        settings.setEnabled(false)
        assertTrue(settings.current().answered)
        assertFalse(checker().checkIfDue())
        assertEquals(0, requests)
    }

    @Test
    fun withoutTheFeatureFlagNothingIsFetchedEvenWhenOn() = runBlocking {
        settings.setEnabled(true)
        assertFalse(checker(featureOn = false).checkIfDue())
        assertEquals(0, requests)
    }

    @Test
    fun atMostOneAttemptPerDay() = runBlocking {
        settings.setEnabled(true)
        val c = checker()
        assertTrue(c.checkIfDue())
        assertEquals(now, settings.current().lastCheckMs)
        now += NoticeChecker.INTERVAL_MS - 1
        assertFalse(c.checkIfDue())
        now += 1
        assertTrue(c.checkIfDue())
        assertEquals(2, requests)
    }

    @Test
    fun aClockMovedLessThanADayEitherWayDoesntMakeACheckDue() = runBlocking {
        settings.setEnabled(true)
        val c = checker()
        assertTrue(c.checkIfDue())
        val first = now
        // Set back an hour: not due (the old rule fetched again here).
        now = first - 60 * 60 * 1000L
        assertFalse(c.checkIfDue())
        // Forward an hour, then back: not due either way.
        now = first + 60 * 60 * 1000L
        assertFalse(c.checkIfDue())
        now = first
        assertFalse(c.checkIfDue())
        assertEquals(1, requests)
        // A full day away in either direction is due once; then that time is the last attempt.
        now = first - NoticeChecker.INTERVAL_MS
        assertTrue(c.checkIfDue())
        assertFalse(c.checkIfDue())
        assertEquals(2, requests)
    }

    @Test
    fun offAndOnTheSameDayCostsNoRequest() = runBlocking {
        settings.setEnabled(true)
        val c = checker()
        assertTrue(c.checkIfDue())
        val first = now
        repeat(3) {
            settings.setEnabled(false)
            assertEquals(first, settings.current().lastCheckMs)
            settings.setEnabled(true)
            now += 60_000
            assertFalse(c.checkIfDue())
        }
        assertEquals(1, requests)
        assertEquals(good, settings.current().file)
        // Due again a day after the first attempt.
        now = first + NoticeChecker.INTERVAL_MS
        assertTrue(c.checkIfDue())
    }

    @Test
    fun aSwitchOffJustBeforeTheClaimSendsNothing() = runBlocking {
        val real = stores.open(File(tmp.root, "r.preferences_pb"))
        val switch = NoticeSettings(real)
        switch.setEnabled(true)
        // The user's off lands between any earlier read of "on" and the claim's edit.
        var flipped = false
        val racing = object : DataStore<Preferences> {
            override val data = real.data
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
                if (!flipped) {
                    flipped = true
                    switch.setEnabled(false)
                }
                return real.updateData(transform)
            }
        }
        val c = NoticeChecker(NoticeSettings(racing), fetcher(), { now }, Dispatchers.IO, true)
        assertFalse(c.checkIfDue())
        assertTrue(flipped)
        assertEquals(0, requests)
        assertNull(switch.current().lastCheckMs)
    }

    @Test
    fun anAttemptThatCantBeStoredSendsNothing() = runBlocking {
        val real = stores.open(File(tmp.root, "f.preferences_pb"))
        real.edit { it[booleanPreferencesKey("notices_enabled")] = true }
        // Reads work; every write fails, as on a full disk.
        val failing = object : DataStore<Preferences> {
            override val data = real.data
            override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences =
                throw IOException("disk full")
        }
        val c = NoticeChecker(NoticeSettings(failing), fetcher(), { now }, Dispatchers.IO, true)
        assertTrue(NoticeSettings(failing).current().enabled)
        assertFalse(c.checkIfDue())
        assertEquals(0, requests)
    }

    @Test
    fun aNewFileKeepsTheDismissalsOfEveryIdItNames() = runBlocking {
        settings.setEnabled(true)
        for (id in listOf("a", "broken", "gone-1", "gone-2")) settings.dismiss(id)
        // "broken" breaks a rule this time (an over-long title): it keeps its dismissal for when it is fixed.
        answer = {
            200 to """{"format": 1, "notices": [{"id": "a", "title": {"en": "T"}, "body": {"en": "B"}},
                {"id": "broken", "title": {"en": "${"x".repeat(NoticeFile.MAX_TITLE_CHARS + 1)}"}, "body": {"en": "B"}}]}"""
        }
        checker().checkIfDue()
        assertEquals(setOf("a", "broken"), settings.current().dismissed)
    }

    @Test
    fun aGoodFileIsStored() = runBlocking {
        settings.setEnabled(true)
        checker().checkIfDue()
        assertEquals(good, settings.current().file)
    }

    @Test
    fun aFailureIsSilentCountsAsTheAttemptAndKeepsTheLastFile() = runBlocking {
        settings.setEnabled(true)
        settings.setFile(good)
        val c = checker()
        for (fail in listOf<() -> Pair<Int, String>>({ throw IOException("offline") }, { 500 to "" }, { 403 to "" }, { 301 to "" })) {
            answer = fail
            assertTrue(c.checkIfDue())
            assertEquals(now, settings.current().lastCheckMs)
            assertEquals(good, settings.current().file)
            // No retry before the next window.
            assertFalse(c.checkIfDue())
            now += NoticeChecker.INTERVAL_MS
        }
        assertEquals(4, requests)
    }

    @Test
    fun aFileTheServerNoLongerOffersIsForgotten() = runBlocking {
        settings.setEnabled(true)
        val c = checker()
        for (gone in listOf<() -> Pair<Int, String>>(
            { 404 to "" },
            { 410 to "" },
            { 200 to """{"format": 2, "notices": []}""" },
            { 200 to "<html>a captive portal</html>" },
            { 200 to " ".repeat(NoticeFile.MAX_BYTES + 1) },
            { 200 to """{"format": 1, "notices": [""" + "[".repeat(20_000) + "]".repeat(20_000) + "]}" },
        )) {
            settings.setFile(good)
            answer = gone
            assertTrue(c.checkIfDue())
            assertNull(settings.current().file)
            now += NoticeChecker.INTERVAL_MS
        }
    }

    @Test
    fun offOnlyHidesItKeepsTheFileTheAttemptAndTheDismissals() = runBlocking {
        settings.setEnabled(true)
        settings.setFile(good)
        settings.setLastCheck(now)
        settings.dismiss("a")
        settings.setEnabled(false)
        val off = settings.current()
        assertFalse(off.enabled)
        assertEquals(good, off.file)
        assertEquals(now, off.lastCheckMs)
        assertEquals(setOf("a"), off.dismissed)
    }

    @Test
    fun switchedOffMidRequestStoresNothingButTheAttemptCounts() = runBlocking {
        settings.setEnabled(true)
        answer = {
            runBlocking { settings.setEnabled(false) }
            200 to good
        }
        assertTrue(checker().checkIfDue())
        assertNull(settings.current().file)
        assertEquals(now, settings.current().lastCheckMs)
    }

    @Test
    fun aSecondCheckWhileOneRunsDoesNothing() = runBlocking {
        settings.setEnabled(true)
        val inFetch = CountDownLatch(1)
        val release = CountDownLatch(1)
        answer = {
            inFetch.countDown()
            release.await(10, TimeUnit.SECONDS)
            200 to good
        }
        val c = checker()
        val first = async(Dispatchers.IO) { c.checkIfDue() }
        try {
            assertTrue(inFetch.await(10, TimeUnit.SECONDS))
            assertFalse(c.checkIfDue())
        } finally {
            release.countDown()
        }
        assertTrue(first.await())
        assertEquals(1, requests)
    }
}
