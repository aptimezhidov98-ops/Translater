package com.example

import com.example.engine.TranslationEngineManager
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {
    private val engine = TranslationEngineManager()

    @Test
    fun textSimilarity_ignoresMinorPunctuationJitter() {
        assertFalse(
            engine.isTextSignificantlyDifferent(
                "Press START to continue!",
                "Press START to continue."
            )
        )
    }

    @Test
    fun textSimilarity_detectsNewDialogueLine() {
        assertTrue(
            engine.isTextSignificantlyDifferent(
                "Welcome to the ancient village, traveler.",
                "Defeat three shadow beasts before dawn."
            )
        )
    }

    @Test
    fun blockTextEquivalent_toleratesSingleCharOcrJitterWhenDigitsMatch() {
        assertTrue(
            engine.isBlockTextEquivalent(
                "Arcane Pulse Damage +20.707",
                "Arcane PuIse Damage +20.707"
            )
        )
    }

    @Test
    fun blockTextEquivalent_detectsNumericStatChange() {
        assertFalse(
            engine.isBlockTextEquivalent(
                "Arcane Pulse Damage +20.707",
                "Arcane Pulse Damage +35.120"
            )
        )
    }

    @Test
    fun blockTextEquivalent_toleratesLongTooltipOcrJitterAndSpaceSplits() {
        assertTrue(
            engine.isBlockTextEquivalent(
                "Arcane Pulse Damage +20.707",
                "Arcane PuIse Dam age +20.707"
            )
        )
    }

    @Test
    fun blockTextEquivalent_detectsDifferentSkillWordWithSameDigits() {
        assertFalse(
            engine.isBlockTextEquivalent(
                "Arcane Pulse Damage +20.707",
                "Arcane Blast Damage +20.707"
            )
        )
    }
}
