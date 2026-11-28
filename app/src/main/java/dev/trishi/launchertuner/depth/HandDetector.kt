package dev.trishi.launchertuner.depth

import kotlin.math.abs

/**
 * Whether the phone is being held or resting on a surface, and the moments it
 * changes.
 *
 * Two cheap, convention-free measurements decide it:
 *
 * - **energy** — the smoothed magnitude of gravity-free acceleration. A phone
 *   lying on a table reads near zero; a hand always trembles, however carefully
 *   it is held, because that is how a hand works.
 * - **wander** — the smoothed rate at which the attitude changes, in degrees per
 *   second. A table holds a heading to a hundredth of a degree; an arm sags and
 *   drifts.
 *
 * Either one on its own is enough to say "held", which is what keeps a very still
 * hand from being mistaken for a desk: tremor fades, drift does not. Leaving needs
 * *both* under the exit ceilings and staying there for [REST_MS], and the exit
 * ceilings sit below the entry ones so the decision cannot flicker at a threshold.
 * The bands are set from a measured desk: a table on its own registers about
 * 0.05 m/s² of tremor and 0.3°/s of drift, because buildings shake.
 *
 * On a device with the lift-to-wake gesture, that sensor's 1 and 0 decide the
 * state outright and these estimates only act as a timeout in case a device never
 * reports the phone back down. On a device without it, the estimates decide both
 * ways. Either way a missed "picked up" heals within a sample or two of movement.
 *
 * Pure arithmetic, no Android: covered by `HandDetectorTest`.
 */
internal class HandDetector(private val usesGesture: Boolean = false) {

    enum class Event { NONE, PICKED_UP, PUT_DOWN }

    var held = false
        private set

    /** Smoothed gravity-free acceleration, m/s². */
    var energy = 0f
        private set

    /** Smoothed attitude change, degrees per second. */
    var wander = 0f
        private set

    private var restingSince = 0L
    private var sinceHeld = 0L

    /**
     * Feed one measurement pair.
     *
     * @param acceleration magnitude of the gravity-free acceleration, m/s².
     * @param degrees      attitude change since the previous sample, degrees.
     * @param seconds      time since the previous sample, seconds.
     * @param now          monotonic clock, milliseconds.
     */
    fun update(acceleration: Float, degrees: Float, seconds: Float, now: Long): Event {
        if (seconds <= 0f) return Event.NONE
        val rate = degrees / seconds
        val alpha = alpha(TAU_S, seconds)
        energy += (abs(acceleration) - energy) * alpha
        wander += (rate - wander) * alpha

        if (!held) {
            if (energy >= HELD_ENERGY || wander >= HELD_WANDER) {
                held = true
                sinceHeld = now
                restingSince = 0L
                return Event.PICKED_UP
            }
            return Event.NONE
        }
        // Held. Leaving needs *both* signals under the desk ceiling and staying
        // there: an arm that pauses for a second is still an arm. A device with the
        // hardware gesture gets a longer grace, because its own sensor will say so
        // when the phone actually goes back down.
        val needed = if (usesGesture) GESTURE_REST_MS else REST_MS
        if (energy < EXIT_ENERGY && wander < EXIT_WANDER) {
            if (restingSince == 0L) restingSince = now
            if (now - restingSince >= needed) return finishRest()
            return Event.NONE
        }
        restingSince = 0L
        return Event.NONE
    }

    private fun finishRest(): Event {
        held = false
        restingSince = 0L
        return Event.PUT_DOWN
    }

    /**
     * The platform's own lift-to-wake gesture says the phone just came off a
     * surface. Trust it: a purpose-built hardware trigger beats waiting for an
     * estimate to cross a threshold.
     */
    fun reportPickUp(now: Long): Event {
        restingSince = 0L
        if (held) return Event.NONE
        held = true
        sinceHeld = now
        return Event.PICKED_UP
    }

    /** The gesture saying the phone is back on a surface. */
    fun reportPutDown(): Event {
        restingSince = 0L
        if (!held) return Event.NONE
        return finishRest()
    }

    /** How long it has been since the phone was picked up, in milliseconds. */
    fun heldFor(now: Long): Long = if (held) now - sinceHeld else 0L

    private fun alpha(tau: Float, dt: Float) = 1f - kotlin.math.exp(-dt / tau)

    private companion object {
        /** Response time of both smoothed signals, seconds. */
        const val TAU_S = 0.30f

        // Measured on a Pixel 9a lying on a desk: 0.05 m/s² of tremor (building
        // vibration is real) and 0.08°/s of drift. Entering "held" therefore needs
        // several times that, while leaving only needs to fall under the desk
        // floor — with the two bands separated, a steady hand keeps the fold and a
        // table never pretends to be one.
        const val HELD_ENERGY = 0.20f
        const val HELD_WANDER = 0.70f
        const val EXIT_ENERGY = 0.12f
        const val EXIT_WANDER = 0.45f

        /** How long both signals must stay low before it counts as put down. */
        const val REST_MS = 3000L

        /** Longer with a gesture, since that sensor is expected to say when it is down. */
        const val GESTURE_REST_MS = 8000L
    }
}
