package app.tune.music.data

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SlowDetectorTest {
    @Test fun quickAnswersAreNotSlow() {
        val d = SlowDetector()
        repeat(6) { d.answer(it * 1000L, 300) }
        assertFalse(d.isSlow(6_000))
    }

    @Test fun oneSlowAnswerIsNotEnough() {
        val d = SlowDetector()
        d.answer(0, 300); d.answer(1_000, 6_000); d.answer(2_000, 400)
        assertFalse(d.isSlow(3_000))
    }

    @Test fun mostlySlowAnswersAreSlow_andTwoQuickOnesClearIt() {
        val d = SlowDetector()
        d.answer(0, 3_000); d.answer(1_000, 4_000); d.answer(2_000, 3_500)
        assertTrue(d.isSlow(3_000))
        d.answer(4_000, 200)
        assertTrue(d.isSlow(4_000))
        d.answer(5_000, 250)
        assertFalse(d.isSlow(5_000))
    }

    @Test fun slowAnswersAreForgottenAfterAMinute() {
        val d = SlowDetector()
        d.answer(0, 3_000); d.answer(1_000, 4_000); d.answer(2_000, 3_500)
        assertTrue(d.isSlow(3_000))
        assertFalse(d.isSlow(70_000))
    }

    @Test fun musicStuckLoadingIsSlow() {
        val d = SlowDetector()
        d.buffering(0, true)
        assertFalse(d.isSlow(3_000))      // a short wait is normal
        assertTrue(d.isSlow(5_500))
        d.buffering(6_000, false)
        assertFalse(d.isSlow(6_000))
    }
}
