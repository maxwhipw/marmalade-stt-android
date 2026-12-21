package app.marmalade.stt.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** [attachEffect]: a broken platform effect never costs the recording, and is released (#134). */
class AttachEffectTest {

    private class Effect

    private val released = mutableListOf<Effect>()

    private fun attach(create: () -> Effect?, enable: (Effect) -> Boolean, release: (Effect) -> Unit = { released += it }) =
        attachEffect("test effect", create, enable, release)

    @Test
    fun `enabled - the effect is kept`() {
        val effect = Effect()
        assertSame(effect, attach({ effect }, { true }))
        assertEquals(emptyList<Effect>(), released)
    }

    @Test
    fun `none on the device - null, nothing to release`() {
        assertNull(attach({ null }, { error("not called") }))
        assertEquals(emptyList<Effect>(), released)
    }

    @Test
    fun `create throws - null`() {
        assertNull(attach({ throw UnsupportedOperationException("no effect engine") }, { true }))
        assertEquals(emptyList<Effect>(), released)
    }

    @Test
    fun `enable throws - released, null`() {
        val effect = Effect()
        assertNull(attach({ effect }, { throw IllegalStateException("effect not initialized") }))
        assertEquals(listOf(effect), released)
    }

    @Test
    fun `enable refused - released, null`() {
        val effect = Effect()
        assertNull(attach({ effect }, { false }))
        assertEquals(listOf(effect), released)
    }

    @Test
    fun `release throwing after a failed enable is swallowed`() {
        assertNull(attach({ Effect() }, { false }, release = { throw IllegalStateException("gone") }))
    }
}
