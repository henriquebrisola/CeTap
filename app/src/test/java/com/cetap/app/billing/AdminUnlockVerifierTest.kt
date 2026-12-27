package com.cetap.app.billing

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AdminUnlockVerifierTest {

    private val testSalt = "test-salt-v1"
    private val secretCode = "super-secret-admin-2026"
    private val expectedHash = AdminUnlockVerifier.sha256Hex("$testSalt:$secretCode")

    @Test
    fun validAdminCodeVerifiesSuccessfully() {
        assertTrue(
            AdminUnlockVerifier.verify(
                inputCode = secretCode,
                expectedHashHex = expectedHash,
                salt = testSalt
            )
        )
    }

    @Test
    fun validAdminCodeTrimsSurroundingWhitespace() {
        assertTrue(
            AdminUnlockVerifier.verify(
                inputCode = "  $secretCode  ",
                expectedHashHex = expectedHash.uppercase(),
                salt = testSalt
            )
        )
    }

    @Test
    fun wrongAdminCodeIsRejected() {
        assertFalse(
            AdminUnlockVerifier.verify(
                inputCode = "wrong-code",
                expectedHashHex = expectedHash,
                salt = testSalt
            )
        )
    }

    @Test
    fun blankInputOrUnconfiguredHashIsRejected() {
        assertFalse(AdminUnlockVerifier.isConfigured(""))
        assertFalse(AdminUnlockVerifier.isConfigured("   "))
        assertFalse(
            AdminUnlockVerifier.verify(
                inputCode = "   ",
                expectedHashHex = expectedHash,
                salt = testSalt
            )
        )
        assertFalse(
            AdminUnlockVerifier.verify(
                inputCode = secretCode,
                expectedHashHex = "",
                salt = testSalt
            )
        )
    }

    @Test
    fun billingUiStateAdsRemovedCombinesSubscriptionAndAdminUnlock() {
        assertFalse(BillingUiState(hasActiveSubscription = false, isAdminUnlocked = false).adsRemoved)
        assertTrue(BillingUiState(hasActiveSubscription = true, isAdminUnlocked = false).adsRemoved)
        assertTrue(BillingUiState(hasActiveSubscription = false, isAdminUnlocked = true).adsRemoved)
        assertTrue(BillingUiState(hasActiveSubscription = true, isAdminUnlocked = true).adsRemoved)
    }
}
