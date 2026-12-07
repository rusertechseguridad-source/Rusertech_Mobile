package com.rusertech.mobile.data.repository

import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

class SosRepeatGuardTest {

    private var now = 1_000_000L
    private lateinit var guard: SosRepeatGuard<Any>

    @Before
    fun setUp() {
        guard = SosRepeatGuard(windowMs = 30_000L, clock = { now })
    }

    @Test
    fun `primer SOS se crea`() {
        assertNull(guard.claimOrReuse("A", hasFreshFix = true, mine = Any()))
    }

    @Test
    fun `mismo conductor dentro de la ventana reutiliza el vigente`() {
        val first = Any()
        guard.claimOrReuse("A", true, first)
        now += 29_999
        assertSame(first, guard.claimOrReuse("A", true, Any()))
    }

    @Test
    fun `al cumplirse la ventana es un SOS nuevo`() {
        guard.claimOrReuse("A", true, Any())
        now += 30_000
        assertNull(guard.claimOrReuse("A", true, Any()))
    }

    @Test
    fun `la ventana no se estira con las pulsaciones absorbidas`() {
        guard.claimOrReuse("A", true, Any())
        now += 20_000
        guard.claimOrReuse("A", true, Any())
        now += 10_000
        assertNull(guard.claimOrReuse("A", true, Any()))
    }

    @Test
    fun `otro conductor no queda absorbido`() {
        guard.claimOrReuse("A", true, Any())
        assertNull(guard.claimOrReuse("B", true, Any()))
    }

    @Test
    fun `SOS sin fix reciente y ahora con fix crea uno nuevo`() {
        guard.claimOrReuse("A", hasFreshFix = false, mine = Any())
        now += 5_000
        val second = Any()
        assertNull(guard.claimOrReuse("A", hasFreshFix = true, mine = second))
        // El nuevo pasa a ser el vigente.
        now += 1_000
        assertSame(second, guard.claimOrReuse("A", hasFreshFix = true, mine = Any()))
    }

    @Test
    fun `SOS sin fix reciente y todavia sin fix reutiliza`() {
        val first = Any()
        guard.claimOrReuse("A", false, first)
        now += 5_000
        assertSame(first, guard.claimOrReuse("A", false, Any()))
    }

    @Test
    fun `SOS con fix reciente y ahora sin fix reutiliza`() {
        val first = Any()
        guard.claimOrReuse("A", true, first)
        now += 5_000
        assertSame(first, guard.claimOrReuse("A", false, Any()))
    }

    @Test
    fun `liberar el vigente deja crear uno nuevo`() {
        val first = Any()
        guard.claimOrReuse("A", true, first)
        guard.release(first)
        assertNull(guard.claimOrReuse("A", true, Any()))
    }

    @Test
    fun `liberar uno que ya no es el vigente no toca al vigente`() {
        val first = Any()
        guard.claimOrReuse("A", true, first)
        guard.claimOrReuse("B", true, Any())
        val vigente = Any()
        guard.claimOrReuse("A", true, vigente)
        guard.release(first)
        now += 1_000
        assertSame(vigente, guard.claimOrReuse("A", true, Any()))
    }
}
