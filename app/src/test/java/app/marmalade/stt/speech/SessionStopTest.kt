package app.marmalade.stt.speech

import org.junit.Assert.assertEquals
import org.junit.Test

/** [SessionStop] (#140): a session's stop reaches its own mic, once the engine has opened it. */
class SessionStopTest {

    private val mic = MicStops()
    private val stop = SessionStop()

    @Test
    fun `a stop before the engine opens the mic is repeated once it does`() {
        stop.stop()
        assertEquals(0, mic.count)
        stop.bind(mic.stop)
        assertEquals(1, mic.count)
    }

    @Test
    fun `a stop while the mic is open reaches it`() {
        stop.bind(mic.stop)
        assertEquals(0, mic.count)
        stop.stop()
        assertEquals(1, mic.count)
    }

    @Test
    fun `another session's stop doesn't reach this one`() {
        val other = SessionStop()
        stop.bind(mic.stop)
        other.stop()
        other.bind(MicStops().stop)
        assertEquals(0, mic.count)
    }
}
