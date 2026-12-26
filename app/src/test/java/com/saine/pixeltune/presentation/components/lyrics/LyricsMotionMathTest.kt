package com.saine.pixeltune.presentation.components.lyrics

import com.saine.pixeltune.data.model.WordSweepStyle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsMotionMathTest {

    @Test
    fun buildEmphasisTable_creates61SamplesStartingAtZeroAndSettlingPositive() {
        val lut = LyricsMotionMath.buildEmphasisTable()
        assertEquals(61, lut.size)
        assertEquals(0f, lut.first(), 1e-4f)
        assertTrue(lut.maxOrNull()!! > 0.6f)
        assertEquals(lut[0], LyricsMotionMath.sampleEmphasisCached(-1f, lut), 1e-4f)
        assertEquals(lut.last(), LyricsMotionMath.sampleEmphasisCached(2f, lut), 1e-4f)
    }

    @Test
    fun emphasisGlowOpacity_followsFourPhaseEnvelope() {
        assertEquals(0f, LyricsMotionMath.emphasisGlowOpacity(-10L, 600L), 1e-4f)
        assertTrue(LyricsMotionMath.emphasisGlowOpacity(250L, 600L) > 0.9f)
        val tail = LyricsMotionMath.emphasisGlowOpacity(1000L, 600L)
        assertTrue("Expected fading tail in (0, 0.4), got $tail", tail in 0.01f..0.4f)
        assertEquals(0f, LyricsMotionMath.emphasisGlowOpacity(1500L, 600L), 1e-4f)
    }

    @Test
    fun wordSweepFraction_respectsStyleModes() {
        assertEquals(0f, LyricsMotionMath.wordSweepFraction(1000L, 2000L, 900L, WordSweepStyle.SMOOTH), 1e-4f)
        assertEquals(1f, LyricsMotionMath.wordSweepFraction(1000L, 2000L, 2000L, WordSweepStyle.SMOOTH), 1e-4f)
        assertEquals(0.5f, LyricsMotionMath.wordSweepFraction(1000L, 2000L, 1500L, WordSweepStyle.SHARP), 1e-4f)
        assertEquals(1f, LyricsMotionMath.wordSweepFraction(1000L, 2000L, 1001L, WordSweepStyle.KARAOKE), 1e-4f)
    }

    @Test
    fun scrollStaggerDelayMs_skipsGapRowsAndUsesHalfFactorUpward() {
        val gapRows = setOf(2)
        val downward = LyricsMotionMath.scrollStaggerDelayMs(rowIndex = 4, activeIndex = 1, gapRowIndices = gapRows, stepDelayMs = 30L)
        // Non-gap steps between 1 and 4 are rows 3 and 4 -> 2 * 30 = 60 ms.
        assertEquals(60L, downward)

        val upward = LyricsMotionMath.scrollStaggerDelayMs(rowIndex = 0, activeIndex = 3, gapRowIndices = gapRows, stepDelayMs = 30L)
        // Non-gap steps between 0 and 3 are rows 1 and 3 -> 2 * 30 * 0.5 = 30 ms.
        assertEquals(30L, upward)

        val clamped = LyricsMotionMath.scrollStaggerDelayMs(rowIndex = 30, activeIndex = 0, stepDelayMs = 10L)
        assertEquals(LyricsMotionMath.MAX_STAGGER_STEPS * 10L, clamped)
    }

    @Test
    fun interludeDotState_honorsEnterLagAndAnticipatoryExit() {
        assertFalse(LyricsMotionMath.interludeDotState(0L, 1500L, 500L).visible)
        assertFalse(LyricsMotionMath.interludeDotState(0L, 5000L, 200L).visible)
        val mid = LyricsMotionMath.interludeDotState(0L, 5000L, 2500L)
        assertTrue(mid.visible)
        assertEquals(1f, mid.visibility, 1e-3f)
        assertTrue(mid.progress in 0.4f..0.7f)
        val exit = LyricsMotionMath.interludeDotState(0L, 5000L, 4800L)
        assertTrue(exit.visibility < 0.5f)
    }
}
