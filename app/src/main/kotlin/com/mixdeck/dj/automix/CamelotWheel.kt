package com.mixdeck.dj.automix

import com.mixdeck.dj.model.HarmonicCompatibility
import com.mixdeck.dj.model.HarmonicMatch
import kotlin.math.abs

/**
 * Pure Camelot Wheel parser, semitone shifter, and harmonic compatibility evaluator.
 * Shifting up by +1 semitone rotates the Camelot wheel by +7 steps (mod 12).
 * Shifting down by -1 semitone rotates the Camelot wheel by +5 steps (mod 12).
 */
object CamelotWheel {

    fun parse(key: String?): Pair<Int, Char>? {
        val trimmed = key?.trim()?.uppercase() ?: return null
        if (trimmed.length < 2 || trimmed.length > 3) return null
        val mode = trimmed.last()
        if (mode != 'A' && mode != 'B') return null
        val num = trimmed.dropLast(1).toIntOrNull() ?: return null
        if (num !in 1..12) return null
        return num to mode
    }

    fun shiftBySemitones(key: String?, semiTones: Int): String? {
        val (num, mode) = parse(key) ?: return null
        if (semiTones == 0) return "$num$mode"
        val step = ((semiTones * 7) % 12 + 12) % 12
        val shifted = ((num - 1 + step) % 12) + 1
        return "$shifted$mode"
    }

    fun evaluate(outKey: String?, inKey: String?, allowPitchFix: Boolean = true): HarmonicMatch {
        val outParsed = parse(outKey)
        val inParsed = parse(inKey)
        if (outParsed == null || inParsed == null) {
            return HarmonicMatch(HarmonicCompatibility.CLASH, 0f, "Key N/A")
        }

        val base = evaluateDirect(outParsed, inParsed)
        if (base == HarmonicCompatibility.PERFECT) {
            return HarmonicMatch(base, 0f, "${outParsed.first}${outParsed.second}→${inParsed.first}${inParsed.second}")
        }
        if (base == HarmonicCompatibility.GOOD) {
            return HarmonicMatch(base, 0f, "${outParsed.first}${outParsed.second}→${inParsed.first}${inParsed.second}")
        }

        if (allowPitchFix) {
            for (shift in intArrayOf(-1, 1)) {
                val shiftedKey = shiftBySemitones("${inParsed.first}${inParsed.second}", shift) ?: continue
                val shiftedParsed = parse(shiftedKey) ?: continue
                if (evaluateDirect(outParsed, shiftedParsed) == HarmonicCompatibility.PERFECT) {
                    val sign = if (shift > 0) "+" else ""
                    return HarmonicMatch(
                        compatibility = HarmonicCompatibility.PITCH_FIXABLE,
                        recommendedPitchSemiTones = shift.toFloat(),
                        label = "${outParsed.first}${outParsed.second}→$shiftedKey ($sign${shift}st)",
                    )
                }
            }
        }

        return HarmonicMatch(HarmonicCompatibility.CLASH, 0f, "${outParsed.first}${outParsed.second}✕${inParsed.first}${inParsed.second}")
    }

    private fun evaluateDirect(outParsed: Pair<Int, Char>, inParsed: Pair<Int, Char>): HarmonicCompatibility {
        val (n1, m1) = outParsed
        val (n2, m2) = inParsed
        val dist = wheelDistance(n1, n2)
        return when {
            m1 == m2 && dist <= 1 -> HarmonicCompatibility.PERFECT
            m1 != m2 && dist == 0 -> HarmonicCompatibility.PERFECT
            m1 == m2 && dist == 2 -> HarmonicCompatibility.GOOD
            m1 != m2 && dist == 1 -> HarmonicCompatibility.GOOD
            else -> HarmonicCompatibility.CLASH
        }
    }

    private fun wheelDistance(a: Int, b: Int): Int {
        val diff = abs(a - b)
        return minOf(diff, 12 - diff)
    }
}
