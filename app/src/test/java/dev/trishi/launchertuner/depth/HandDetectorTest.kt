package dev.trishi.launchertuner.depth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Test

/**
 * Guards for "is this phone being held". A false "held" costs nothing; a false
 * "on a surface" makes the effect refuse to work in someone's hand, so the tests
 * lean that way.
 */
class HandDetectorTest {

    private val dt = 0.02f

    /** Runs [seconds] of the given tremor and attitude drift, counting events. */
    private fun run(
        detector: HandDetector,
        seconds: Float,
        tremor: (Float) -> Float,
        drift: (Float) -> Float,
        startedAt: Long = 0L,
        flat: Boolean = false,
    ): Int {
        var events = 0
        val samples = (seconds / dt).toInt()
        for (i in 0..samples) {
            val t = i * dt
            if (detector.update(tremor(t), abs(drift(t)) * dt, dt, startedAt + (t * 1000).toLong(), flat) !=
                HandDetector.Event.NONE
            ) {
                events++
            }
        }
        return events
    }

    private fun noTremor() = { _: Float -> 0.015f }
    private fun tableDrift() = { _: Float -> 0.04f }

    @Test
    fun aPhoneOnATableIsNeverHeld() {
        val detector = HandDetector()
        assertEquals(0, run(detector, 10f, noTremor(), tableDrift(), flat = true))
        assertFalse(detector.held)
    }

    /**
     * Logged from a Pixel 9a actually lying on a desk: 0.052 m/s² of tremor and
     * 0.08°/s of drift, because a building always shakes a table. A hand must be
     * clearly above that to count, and a desk must be clearly below it to leave.
     */
    @Test
    fun theMeasuredDeskSignalIsNeitherHeldNorSticky() {
        val deskTremor = { _: Float -> 0.052f }
        val deskDrift = { _: Float -> 0.08f }
        val detector = HandDetector()
        assertEquals(0, run(detector, 10f, deskTremor, deskDrift))
        assertFalse("a desk is not a hand", detector.held)
        run(detector, 1f, { 1.2f }, { 6f })
        assertTrue(detector.held)
        // The estimates need about a second to fall to desk level, then 2.5 s of
        // rest before the phone counts as put down.
        val events = run(detector, 11f, deskTremor, deskDrift, startedAt = 10_000L, flat = true)
        assertEquals(1, events)
        assertFalse("a desk must be able to end the hold", detector.held)
    }

    @Test
    fun liftingItOffTheTableIsDetectedOnce() {
        val detector = HandDetector()
        run(detector, 1f, noTremor(), tableDrift(), flat = true)
        // The lift itself: a second of real acceleration, then a hand holding still.
        val held = { t: Float -> if (t < 1f) 0.9f + 0.4f * sin(t * 9f) else 0.11f + 0.05f * sin(t * 7f) }
        val drifting = { t: Float -> if (t < 1f) 40f else 1.2f }
        val events = run(detector, 3f, held, drifting)
        assertTrue(detector.held)
        assertEquals(1, events)
    }

    /**
     * The important one: an unnaturally steady hand has almost no tremor, but an
     * arm always drifts. Losing the fold here is the bug users report as "it
     * stopped working while I was holding it".
     */
    @Test
    fun aVeryStillHandStillCountsAsHeld() {
        val detector = HandDetector()
        run(detector, 1f, { 1.2f }, { 30f })
        assertTrue(detector.held)
        val events = run(detector, 8f, noTremor(), { 0.5f })     // tremor gone, drift stays
        assertEquals(0, events)
        assertTrue(detector.held)
    }

    @Test
    fun settingItDownTakesAWhileAndFiresOnce() {
        val detector = HandDetector()
        run(detector, 1f, { 1.2f }, { 30f })
        assertTrue(detector.held)
        val rest = run(detector, 4f, noTremor(), tableDrift(), startedAt = 10_000L, flat = true)
        assertEquals("a moment on a table must not drop the fold", 0, rest)
        assertTrue(detector.held)
        val more = run(detector, 9f, noTremor(), tableDrift(), startedAt = 14_000L, flat = true)
        assertEquals(1, more)
        assertFalse(detector.held)
    }

    @Test
    fun aBriefPauseInTheAirKeepsTheFold() {
        val detector = HandDetector()
        run(detector, 1f, { 1.2f }, { 30f })
        run(detector, 5f, noTremor(), tableDrift(), startedAt = 10_000L, flat = true)     // a moment face up
        assertTrue(detector.held)
        run(detector, 0.2f, { 0.5f }, { 5f }, startedAt = 15_000L)                        // moves again
        run(detector, 5f, noTremor(), tableDrift(), startedAt = 16_000L, flat = true)     // rests again
        assertTrue("the rest timer restarts after motion", detector.held)
    }

    @Test
    fun theHardwareLiftGesturePinsTheStateImmediately() {
        val detector = HandDetector()
        run(detector, 5f, noTremor(), tableDrift())
        assertEquals(HandDetector.Event.PICKED_UP, detector.reportPickUp(5000L))
        assertTrue(detector.held)
        assertEquals("repeated triggers do not re-fire", HandDetector.Event.NONE, detector.reportPickUp(5100L))
    }

    /**
     * On a device with the lift-to-wake sensor, that state is the answer: 1 up, 0
     * down. The estimates are only a backstop, so a desk must not hold the state
     * open and a missed "up" must still recover from motion.
     */
    @Test
    fun theHardwareGestureDecidesOutright() {
        val detector = HandDetector()
        assertEquals(0, run(detector, 5f, { 0.052f }, { 0.08f }, flat = true))
        assertFalse("a desk is not a hand", detector.held)

        // The gesture lifting it: held at once, from desk-level motion data.
        assertEquals(HandDetector.Event.PICKED_UP, detector.reportPickUp(5000L))
        assertEquals("repeated lifts do not re-fire", HandDetector.Event.NONE, detector.reportPickUp(5100L))
        // Held and upright: a quarter of a minute of desk-level signal must not end
        // it, because only lying flat counts as a surface.
        assertEquals(0, run(detector, 15f, { 0.052f }, { 0.3f }, startedAt = 5000L))
        assertTrue("upright is never a table", detector.held)
        // The gesture putting it back down.
        assertEquals(HandDetector.Event.PUT_DOWN, detector.reportPutDown())
        assertFalse(detector.held)
        assertEquals("repeated put-downs do not re-fire", HandDetector.Event.NONE, detector.reportPutDown())
    }

    /**
     * The false negative that would ruin the effect: a phone held very still in a
     * hand measures just like one lying on a desk — the same 0.05 m/s² of tremor —
     * except that it is not flat. Ten minutes of that must not end the fold.
     */
    @Test
    fun aSteadyHandIsNeverMistakenForADesk() {
        val detector = HandDetector()
        run(detector, 1f, { 1.2f }, { 6f })
        assertTrue(detector.held)
        assertEquals(0, run(detector, 600f, { 0.045f }, { 0.05f }, startedAt = 10_000L))
        assertTrue(detector.held)
    }

    @Test
    fun aMissedGestureStillRecoversFromMotion() {
        val detector = HandDetector()
        assertEquals(1, run(detector, 2f, { 0.4f }, { 2f }, startedAt = 20_000L))
        assertTrue(detector.held)
    }

    @Test
    fun noSampleMeansNoOpinion() {
        val detector = HandDetector()
        assertEquals(HandDetector.Event.NONE, detector.update(5f, 90f, 0f, 0L, flat = true))
        assertFalse(detector.held)
    }
}
