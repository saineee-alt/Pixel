package com.saine.pixeltune.presentation.components.lyrics

import com.saine.pixeltune.data.model.WordSweepStyle
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Pure-Kotlin animation math and lookup tables for Apple Music-style word sweeps,
 * syllable emphasis springs, glow envelopes, staggered wave scrolling, and
 * instrumental countdown dots. Zero Android/Compose dependencies so every curve
 * can be unit-tested on the JVM.
 */
object LyricsMotionMath {

    /** 61-sample lookup table spanning 0.0..1.0 normalized progress (step = 1/60). */
    const val EMPHASIS_LUT_SIZE = 61
    const val DEFAULT_EMPHASIS_RESPONSE_SEC = 0.42f
    const val MAX_STAGGER_STEPS = 12
    const val RELAX_UPWARD_DELAY_FACTOR = 0.5f

    /** Apple Music interlude timing from GapLineView: 310 ms enter lag, 780 ms exit lead. */
    const val INTERLUDE_ENTER_LAG_MS = 310L
    const val INTERLUDE_EXIT_LEAD_MS = 780L
    const val MIN_INTERLUDE_GAP_MS = 2200L

    /**
     * Critically/slightly underdamped spring response used for active syllable lift
     * and pop. Produces a fast rise with subtle overshoot and graceful settle.
     */
    fun emphasisSpringProgress(
        elapsedSec: Float,
        responseSec: Float = DEFAULT_EMPHASIS_RESPONSE_SEC,
        dampingRatio: Float = 0.72f
    ): Float {
        if (elapsedSec <= 0f) return 0f
        val safeResponse = responseSec.coerceAtLeast(0.08f)
        val omega = (2.0 * PI / safeResponse).toFloat()
        val zeta = dampingRatio.coerceIn(0.25f, 1.5f)
        val t = elapsedSec

        return if (zeta < 1f) {
            val omegaD = omega * sqrt(1f - zeta * zeta)
            val envelope = exp(-zeta * omega * t)
            val value = 1f - envelope * (cos(omegaD * t) + (zeta / sqrt(1f - zeta * zeta)) * sin(omegaD * t))
            value
        } else if (abs(zeta - 1f) < 1e-4f) {
            val envelope = exp(-omega * t)
            1f - envelope * (1f + omega * t)
        } else {
            val s = sqrt(zeta * zeta - 1f)
            val r1 = -omega * (zeta - s)
            val r2 = -omega * (zeta + s)
            val c1 = r2 / (r2 - r1)
            val c2 = -r1 / (r2 - r1)
            1f - (c1 * exp(r1 * t) + c2 * exp(r2 * t))
        }
    }

    /**
     * Precomputes a 61-entry emphasis lift table (0..1) over [durationSec].
     * Peaks cleanly during the syllable onset and settles gently toward the baseline.
     */
    fun buildEmphasisTable(
        durationSec: Float = 0.65f,
        size: Int = EMPHASIS_LUT_SIZE
    ): FloatArray {
        val table = FloatArray(size.coerceAtLeast(2))
        val maxIdx = table.lastIndex
        for (i in 0..maxIdx) {
            val u = i.toFloat() / maxIdx.toFloat()
            val t = u * durationSec
            // Smooth bell-shaped rise + damped spring settle
            val rise = emphasisSpringProgress(t, responseSec = 0.28f, dampingRatio = 0.68f).coerceIn(0f, 1.18f)
            val decay = (1f - u * u * 0.35f).coerceAtLeast(0.65f)
            table[i] = (rise * decay).coerceIn(0f, 1.2f)
        }
        return table
    }

    /** Cached default emphasis LUT reused across frames with zero allocation. */
    private val defaultEmphasisLut: FloatArray = buildEmphasisTable()

    /**
     * Linearly interpolates a value from [table] at normalized [progress] in `0f..1f`.
     */
    fun sampleEmphasisCached(
        progress: Float,
        table: FloatArray = defaultEmphasisLut
    ): Float {
        if (table.isEmpty()) return 0f
        if (progress <= 0f) return table[0]
        if (progress >= 1f) return table[table.lastIndex]
        val scaled = progress * table.lastIndex
        val low = scaled.toInt().coerceIn(0, table.lastIndex - 1)
        val frac = scaled - low
        return table[low] + (table[low + 1] - table[low]) * frac
    }

    /**
     * Four-phase glow envelope inspired by Morphe's `WordSweepAnimator`:
     * quick attack -> bright sustain -> gentle roll-off -> soft afterglow fade.
     */
    fun emphasisGlowOpacity(elapsedMs: Long, wordDurationMs: Long): Float {
        val duration = wordDurationMs.coerceAtLeast(180L).toFloat()
        val t = elapsedMs.toFloat()
        val attackEnd = (duration * 0.18f).coerceIn(45f, 140f)
        val sustainEnd = (duration * 0.72f).coerceAtLeast(attackEnd + 40f)
        val releaseEnd = duration + 320f
        val afterglowEnd = releaseEnd + 220f

        return when {
            t < 0f -> 0f
            t < attackEnd -> {
                val u = (t / attackEnd).coerceIn(0f, 1f)
                smoothstep(u)
            }
            t < sustainEnd -> 1f
            t < releaseEnd -> {
                val u = ((t - sustainEnd) / (releaseEnd - sustainEnd)).coerceIn(0f, 1f)
                1f - 0.65f * smoothstep(u)
            }
            t < afterglowEnd -> {
                val u = ((t - releaseEnd) / (afterglowEnd - releaseEnd)).coerceIn(0f, 1f)
                0.35f * (1f - smoothstep(u))
            }
            else -> 0f
        }.coerceIn(0f, 1f)
    }

    /**
     * Computes left-to-right fill fraction `0f..1f` for a word or syllable at [nowMs].
     */
    fun wordSweepFraction(
        startMs: Long,
        endMs: Long,
        nowMs: Long,
        style: WordSweepStyle
    ): Float {
        if (nowMs < startMs) return 0f
        val safeEnd = maxOf(endMs, startMs + 40L)
        if (nowMs >= safeEnd) return 1f
        return when (style) {
            WordSweepStyle.KARAOKE -> 1f
            WordSweepStyle.SHARP -> {
                ((nowMs - startMs).toFloat() / (safeEnd - startMs).toFloat()).coerceIn(0f, 1f)
            }
            WordSweepStyle.SMOOTH -> {
                val raw = ((nowMs - startMs).toFloat() / (safeEnd - startMs).toFloat()).coerceIn(0f, 1f)
                // Slight ease-out curve gives long syllables a fluid vocal glide feel.
                raw * 0.85f + smoothstep(raw) * 0.15f
            }
        }
    }

    /**
     * Normalized spring value (`zeta = 0.78`) mirroring Morphe's `LyricsSpring` for wave
     * scroll settling and line focus transitions.
     */
    fun lyricsSpringValue(
        elapsedSec: Float,
        stiffness: Float = 240f,
        dampingRatio: Float = 0.78f
    ): Float {
        if (elapsedSec <= 0f) return 0f
        val omega = sqrt(stiffness.coerceAtLeast(10f))
        val zeta = dampingRatio.coerceIn(0.3f, 1.3f)
        return if (zeta < 1f) {
            val omegaD = omega * sqrt(1f - zeta * zeta)
            val env = exp(-zeta * omega * elapsedSec)
            1f - env * (cos(omegaD * elapsedSec) + (zeta / sqrt(1f - zeta * zeta)) * sin(omegaD * elapsedSec))
        } else {
            val env = exp(-omega * elapsedSec)
            1f - env * (1f + omega * elapsedSec)
        }
    }

    /**
     * Computes staggered wave delay (in milliseconds) for a row during scroll transitions,
     * excluding blank/interlude gap rows from the stagger step count.
     *
     * Lines relaxing upward above the active line animate with half the delay factor
     * so they settle crisp and out of the way.
     */
    fun scrollStaggerDelayMs(
        rowIndex: Int,
        activeIndex: Int,
        gapRowIndices: Set<Int> = emptySet(),
        stepDelayMs: Long = 34L
    ): Long {
        if (rowIndex == activeIndex) return 0L
        val start = minOf(rowIndex, activeIndex)
        val end = maxOf(rowIndex, activeIndex)
        var nonGapSteps = 0
        for (idx in (start + 1)..end) {
            if (idx !in gapRowIndices) nonGapSteps++
        }
        val clampedSteps = nonGapSteps.coerceIn(0, MAX_STAGGER_STEPS)
        val rawDelay = clampedSteps * stepDelayMs
        return if (rowIndex < activeIndex) {
            (rawDelay * RELAX_UPWARD_DELAY_FACTOR).toLong()
        } else {
            rawDelay
        }
    }

    /**
     * Returns whether an instrumental gap should show a countdown indicator, plus
     * `(visibilityAlpha 0..1, progress 0..1)` timed with a 310 ms entrance lag and
     * 780 ms anticipatory exit before the next vocal line begins.
     */
    fun interludeDotState(
        gapStartMs: Long,
        gapEndMs: Long,
        nowMs: Long
    ): InterludeDotState {
        val gapDuration = gapEndMs - gapStartMs
        if (gapDuration < MIN_INTERLUDE_GAP_MS) {
            return InterludeDotState(visible = false, visibility = 0f, progress = 0f)
        }
        val showStart = gapStartMs + INTERLUDE_ENTER_LAG_MS
        val exitStart = (gapEndMs - INTERLUDE_EXIT_LEAD_MS).coerceAtLeast(showStart + 300L)
        if (nowMs < showStart || nowMs > gapEndMs) {
            return InterludeDotState(visible = false, visibility = 0f, progress = 0f)
        }

        val fadeInDuration = 280f
        val fadeOutDuration = (gapEndMs - exitStart).coerceAtLeast(180L).toFloat()
        val visibility = when {
            nowMs < showStart + fadeInDuration.toLong() ->
                smoothstep(((nowMs - showStart) / fadeInDuration).coerceIn(0f, 1f))
            nowMs >= exitStart ->
                1f - smoothstep(((nowMs - exitStart) / fadeOutDuration).coerceIn(0f, 1f))
            else -> 1f
        }.coerceIn(0f, 1f)

        val progress = ((nowMs - showStart).toFloat() / (exitStart - showStart).coerceAtLeast(1L).toFloat())
            .coerceIn(0f, 1f)

        return InterludeDotState(
            visible = visibility > 0.01f,
            visibility = visibility,
            progress = progress
        )
    }

    /**
     * Individual dot illumination `(fill 0..1, scale)` for a 3-dot Apple Music countdown.
     */
    fun interludeSingleDot(progress: Float, dotIndex: Int, dotCount: Int = 3): Pair<Float, Float> {
        val clamped = progress.coerceIn(0f, 1f)
        val seg = 1f / dotCount.toFloat()
        val start = dotIndex * seg
        val fill = ((clamped - start) / seg).coerceIn(0f, 1f)
        // Subtle breathing swell as each dot fills up.
        val pulse = sin(fill * PI).toFloat() * 0.16f
        val scale = 0.88f + fill * 0.14f + pulse
        return smoothstep(fill) to scale
    }

    /** Depth-of-field blur radius (dp) matching Morphe's `LyricsViewSupport` ladder. */
    fun depthBlurRadiusDp(distanceFromCurrent: Int, maxBlurDp: Float = 4.5f): Float = when (distanceFromCurrent) {
        0 -> 0f
        1 -> (maxBlurDp * (1.5f / 4.5f)).coerceAtLeast(0f)
        2 -> (maxBlurDp * (3.0f / 4.5f)).coerceAtLeast(0f)
        else -> maxBlurDp.coerceAtLeast(0f)
    }

    fun smoothstep(t: Float): Float {
        val c = t.coerceIn(0f, 1f)
        return c * c * (3f - 2f * c)
    }
}

data class InterludeDotState(
    val visible: Boolean,
    val visibility: Float,
    val progress: Float
)
