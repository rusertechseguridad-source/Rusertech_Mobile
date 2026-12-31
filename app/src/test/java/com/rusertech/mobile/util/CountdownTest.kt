package com.rusertech.mobile.util

import org.junit.Assert.assertEquals
import org.junit.Test

class CountdownTest {
    @Test fun secondsRoundUpAndStopAtZero() {
        assertEquals(30, Countdown.secondsLeft(30_000, 0))
        assertEquals(1, Countdown.secondsLeft(30_000, 29_001))
        assertEquals(0, Countdown.secondsLeft(30_000, 30_000))
        assertEquals(0, Countdown.secondsLeft(30_000, 99_000))
    }

    @Test fun ticksKeepAFixedPace() {
        assertEquals(5_000, Countdown.untilNextTick(1_000, 5_000, 1_000))
        assertEquals(1, Countdown.untilNextTick(1_000, 5_000, 5_999))
        assertEquals(5_000, Countdown.untilNextTick(1_000, 5_000, 6_000))
    }
}
