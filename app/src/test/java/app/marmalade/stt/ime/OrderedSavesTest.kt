package app.marmalade.stt.ime

import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OrderedSavesTest {

    @Test
    fun `saves run one at a time in the order asked, even when each suspends mid-write (#246)`() {
        val saves = OrderedSaves()
        val log = Collections.synchronizedList(mutableListOf<String>())
        val done = CountDownLatch(200)
        repeat(200) { i ->
            saves.launch {
                log += "start $i"
                yield()
                delay(1)
                log += "end $i"
                done.countDown()
            }
        }
        assertTrue("every save ran", done.await(30, TimeUnit.SECONDS))
        assertEquals((0 until 200).flatMap { listOf("start $it", "end $it") }, log.toList())
    }
}
