package com.mixdeck.dj.automix

import com.mixdeck.dj.model.HarmonicCompatibility
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CamelotWheelTest {
    @Test
    fun perfectMatchesSameAdjacentAndRelative() {
        assertEquals(HarmonicCompatibility.PERFECT, CamelotWheel.evaluate("8A", "8A").compatibility)
        assertEquals(HarmonicCompatibility.PERFECT, CamelotWheel.evaluate("12A", "1A").compatibility)
        assertEquals(HarmonicCompatibility.PERFECT, CamelotWheel.evaluate("1B", "12B").compatibility)
        assertEquals(HarmonicCompatibility.PERFECT, CamelotWheel.evaluate("8A", "8B").compatibility)
    }

    @Test
    fun goodMatchesEnergyBoostAndDiagonal() {
        assertEquals(HarmonicCompatibility.GOOD, CamelotWheel.evaluate("8A", "10A").compatibility)
        assertEquals(HarmonicCompatibility.GOOD, CamelotWheel.evaluate("8A", "9B").compatibility)
    }

    @Test
    fun pitchFixableRecommendsSingleSemitoneShiftAndWrapsWheel() {
        // 8A -> 3A is +7 on Camelot wheel (+1 semitone); shifting 3A by -1 semitone gives 8A
        val m = CamelotWheel.evaluate("8A", "3A", allowPitchFix = true)
        assertEquals(HarmonicCompatibility.PITCH_FIXABLE, m.compatibility)
        assertEquals(-1f, m.recommendedPitchSemiTones, 0.001f)
        assertEquals("8A", CamelotWheel.shiftBySemitones("3A", -1))
        assertEquals("3A", CamelotWheel.shiftBySemitones("8A", +1))
        // When key lock off (allowPitchFix = false), falls back to CLASH with 0st
        val disabled = CamelotWheel.evaluate("8A", "3A", allowPitchFix = false)
        assertEquals(HarmonicCompatibility.CLASH, disabled.compatibility)
        assertEquals(0f, disabled.recommendedPitchSemiTones, 0.001f)
    }

    @Test
    fun nullOrMalformedKeysDegradeSafelyToClash() {
        assertNull(CamelotWheel.parse(null))
        assertNull(CamelotWheel.parse("13A"))
        assertNull(CamelotWheel.shiftBySemitones("bad", 1))
        val m = CamelotWheel.evaluate(null, "8A")
        assertEquals(HarmonicCompatibility.CLASH, m.compatibility)
        assertEquals(0f, m.recommendedPitchSemiTones, 0.001f)
    }
}
