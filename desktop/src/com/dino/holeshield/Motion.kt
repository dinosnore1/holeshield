package com.dino.holeshield

import java.util.function.DoubleConsumer
import javax.swing.SwingUtilities
import javax.swing.Timer
import kotlin.math.pow

/**
 * Frame paced tween driver for the desktop UI.
 *
 * A single 16 ms Swing timer (about 60 frames per second) drives every
 * running animation, so widgets share one clock and the timer stops as soon
 * as nothing is moving. Animations are short and repaint only the widget that
 * changed, which keeps the panels smooth without a render loop.
 */
object Motion {

    /** One frame at 60 fps. */
    const val FRAME_MS = 16

    fun interface Easing {
        fun apply(t: Double): Double
    }

    @JvmField
    val EASE_OUT: Easing = Easing { t -> 1 - (1 - t).pow(3) }

    @JvmField
    val EASE_IN_OUT: Easing = Easing { t ->
        if (t < 0.5) {
            4 * t * t * t
        } else {
            1 - (-2 * t + 2).pow(3) / 2
        }
    }

    private val ACTIVE: MutableList<Tween> = ArrayList()
    private var timer: Timer? = null

    /** An animation handle; [stop] freezes it where it is. */
    class Tween(
        private val from: Double,
        private val to: Double,
        private val duration: Int,
        private val easing: Easing,
        private val frame: DoubleConsumer,
    ) {
        private val start: Long = System.nanoTime()
        private var stopped = false

        fun stop() {
            stopped = true
        }

        internal fun step(): Boolean {
            if (stopped) return false
            val progress = (System.nanoTime() - start) / 1_000_000.0 / duration
            if (progress >= 1) {
                frame.accept(to)
                return false
            }
            frame.accept(from + (to - from) * easing.apply(progress))
            return true
        }
    }

    /**
     * Animates a value from [from] to [to]. With a zero duration or a
     * negligible distance the target is applied immediately.
     */
    @JvmStatic
    fun tween(
        from: Double,
        to: Double,
        durationMs: Int,
        easing: Easing,
        frame: DoubleConsumer,
    ): Tween {
        if (durationMs <= 0 || kotlin.math.abs(to - from) < 0.001) {
            frame.accept(to)
            return Tween(to, to, 0, EASE_OUT, frame)
        }
        val tween = Tween(from, to, durationMs, easing, frame)
        if (SwingUtilities.isEventDispatchThread()) {
            start(tween)
        } else {
            SwingUtilities.invokeLater { start(tween) }
        }
        return tween
    }

    private fun start(tween: Tween) {
        ACTIVE.add(tween)
        ensureTimer()
    }

    private fun ensureTimer() {
        var current = timer
        if (current == null) {
            current = Timer(FRAME_MS) { tick() }
            current.isCoalesce = true
            timer = current
        }
        if (!current.isRunning) current.start()
    }

    private fun tick() {
        if (ACTIVE.isEmpty()) {
            stopTimer()
            return
        }
        val frame = ArrayList(ACTIVE)
        for (tween in frame) {
            if (!tween.step()) ACTIVE.remove(tween)
        }
        if (ACTIVE.isEmpty()) stopTimer()
    }

    private fun stopTimer() {
        val current = timer
        if (current != null && current.isRunning) current.stop()
    }
}
