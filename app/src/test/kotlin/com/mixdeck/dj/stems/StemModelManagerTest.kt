package com.mixdeck.dj.stems

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class StemModelManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sha256VerificationAcceptsExactAndRejectsTampered() {
        val f = tempFolder.newFile("model.bin")
        f.writeText("mixdeck-htdemucs-test")
        val actual = StemModelManager.sha256Hex(f)
        assertTrue(StemModelManager.isValidSha256(actual, actual.uppercase()))
        assertEquals(64, actual.length)

        f.writeText("mixdeck-htdemucs-tampered")
        val tampered = StemModelManager.sha256Hex(f)
        assertFalse(StemModelManager.isValidSha256(tampered, actual))
    }
}
