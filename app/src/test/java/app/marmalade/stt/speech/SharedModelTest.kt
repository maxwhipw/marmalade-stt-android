package app.marmalade.stt.speech

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** #192 round 1: the installer deletes a pack model's files only while no load of it is reading them. */
class SharedModelTest {
    private class Model : AutoCloseable {
        override fun close() = Unit
    }

    @Test
    fun `ifNotLoading refuses while a load runs and runs once it has finished`() {
        val inLoad = CountDownLatch(1)
        val finishLoad = CountDownLatch(1)
        val shared = SharedModel<String, Model>("test", "failed") {
            inLoad.countDown()
            check(finishLoad.await(10, TimeUnit.SECONDS)) { "the test never let the load finish" }
            Model()
        }
        val loader = thread(name = "test-load") { shared.get("key") }
        try {
            assertTrue(inLoad.await(10, TimeUnit.SECONDS))
            assertNull("refused while loading", shared.ifNotLoading { error("ran while a load was reading the files") })
        } finally {
            finishLoad.countDown()
            loader.join(10_000)
        }
        assertEquals("ran", shared.ifNotLoading { "ran" })
    }

    @Test
    fun `no load starts while ifNotLoading runs`() {
        var loads = 0
        val shared = SharedModel<String, Model>("test", "failed") { loads++; Model() }
        val inside = CountDownLatch(1)
        val leave = CountDownLatch(1)
        val holder = thread(name = "test-hold") { shared.ifNotLoading { inside.countDown(); leave.await(10, TimeUnit.SECONDS) } }
        var getter: Thread? = null
        try {
            assertTrue(inside.await(10, TimeUnit.SECONDS))
            getter = thread(name = "test-get") { shared.get("key") }
            getter.join(200)
            assertEquals("no load while the files may be going", 0, loads)
        } finally {
            leave.countDown()
            holder.join(10_000)
        }
        getter!!.join(10_000)
        assertEquals(1, loads)
    }
}
