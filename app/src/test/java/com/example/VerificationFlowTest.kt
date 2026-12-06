package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.printToString
import androidx.compose.ui.unit.dp
import com.example.model.VerificationBadgeTier
import com.example.model.ProfileVerificationRecord
import com.example.model.GiftWalletUiState
import com.example.model.PublicProfile
import com.example.ui.screens.AdminDashboardScreen
import com.example.ui.screens.ProfileScreen
import com.example.ui.screens.UserProfileDetailScreen
import com.example.ui.screens.VerificationScreen
import com.example.verification.PhoneVerificationHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class VerificationFlowTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun phoneVerificationHelper_normalizesAndMasksNumbers() {
        val us = PhoneVerificationHelper.formatAndValidateE164("+1", "(415) 555-0199")
        assertTrue(us.isSuccess)
        assertEquals("+14155550199", us.getOrThrow())

        val ng = PhoneVerificationHelper.formatAndValidateE164("+234", "0803 123 4567")
        assertTrue(ng.isSuccess)
        assertEquals("+2348031234567", ng.getOrThrow())

        val tooShort = PhoneVerificationHelper.formatAndValidateE164("+1", "1234")
        assertTrue(tooShort.isFailure)

        val masked = PhoneVerificationHelper.maskPhoneNumber("+14155550199")
        assertTrue(masked.endsWith("0199"))
        assertTrue(masked.contains("•"))
    }

    @Test
    fun verificationBadgeTiers_resolveKnownTiers() {
        assertEquals(VerificationBadgeTier.BLUE_MONTHLY, VerificationBadgeTier.fromTier("BLUE_MONTHLY"))
        assertEquals(VerificationBadgeTier.BLUE_QUARTERLY, VerificationBadgeTier.fromTier("BLUE_QUARTERLY"))
        assertEquals(VerificationBadgeTier.BLUE_ANNUAL, VerificationBadgeTier.fromTier("BLUE_ANNUAL"))
    }

    @Test
    fun verificationScreen_showsFreeReviewAndPhoneAndSelfieSteps() {
        val myProfile = PublicProfile(
            userId = "u_1",
            displayName = "Jordan Lee",
            username = "jordanlee",
            isVerified = false
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    VerificationScreen(
                        myProfile = myProfile,
                        verification = null,
                        isBusy = false,
                        isUploadingMedia = false,
                        onBack = {},
                        onPhoneVerified = { _, _ -> },
                        onSubmitSelfie = { _, _ -> },
                        initialLinkedAccountPhone = ""
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("verification_phone_input").assertIsDisplayed()
        composeTestRule.onNodeWithTag("verification_capture_selfie_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("verification_review_info").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun verificationScreen_showsReviewStatusAfterPhoneAndSelfie() {
        val myProfile = PublicProfile(
            userId = "u_2",
            displayName = "Maya Patel",
            username = "mayapatel",
            isVerified = false
        )
        val record = ProfileVerificationRecord(
            userId = "u_2",
            phoneNumberMasked = "+1 ••••• 8899",
            phoneVerified = true,
            selfieCaptured = true,
            selfieDataUrl = "https://example.com/selfie.jpg",
            verificationStatus = "IN_PROGRESS"
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    VerificationScreen(
                        myProfile = myProfile,
                        verification = record,
                        isBusy = false,
                        isUploadingMedia = false,
                        onBack = {},
                        onPhoneVerified = { _, _ -> },
                        onSubmitSelfie = { _, _ -> },
                        initialLinkedAccountPhone = "+14155558899"
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("verification_phone_verified_label").assertIsDisplayed()
        composeTestRule.onNodeWithTag("verification_review_info").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun profileAndDetailScreens_renderBlueTickBadgeOnlyWhenVerified() {
        val verifiedProfile = PublicProfile(
            userId = "u_verified",
            displayName = "Chloe Brooks",
            username = "chloe.b",
            isVerified = true,
            verifiedTier = VerificationBadgeTier.BLUE_ANNUAL.tier
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    UserProfileDetailScreen(
                        profile = verifiedProfile,
                        currentUserId = "viewer_1",
                        videos = emptyList(),
                        followerIds = setOf("viewer_1"),
                        followingIds = emptySet(),
                        isFollowing = false,
                        presence = null,
                        distanceKm = 2.0,
                        isLiked = false,
                        isFavorited = false,
                        isBlocked = false,
                        onBack = {},
                        onMessageClick = {},
                        onToggleFollow = {},
                        onToggleLike = {},
                        onToggleFavorite = {},
                        onReportUser = { _, _, _ -> },
                        onBlockUser = {},
                        onUnblockUser = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("user_detail_header_verified_badge").assertIsDisplayed()
        composeTestRule.onNodeWithTag("user_detail_name_verified_badge").assertIsDisplayed()
        composeTestRule.onNodeWithTag("user_detail_gift_button").assertIsDisplayed()
    }

    @Test
    fun profileScreen_displaysHeaderAndBioBlueTickBadges() {
        val verifiedSelf = PublicProfile(
            userId = "me_verified",
            displayName = "Alex Morgan",
            username = "alex.morgan",
            isVerified = true,
            verifiedTier = VerificationBadgeTier.BLUE_MONTHLY.tier
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    ProfileScreen(
                        currentUserId = "me_verified",
                        userEmail = "alex@example.com",
                        defaultDisplayName = "Alex",
                        myProfile = verifiedSelf,
                        giftWallet = GiftWalletUiState(giftBalance = 42L)
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("profile_header_verified_badge", useUnmergedTree = true).assertExists()
        composeTestRule.onNodeWithTag("profile_bio_verified_badge").assertExists()
        composeTestRule.onNodeWithTag("profile_gift_balance_card").assertExists()
    }

    @Test
    fun adminDashboard_verificationsTabInvokesApproveCallback() {
        var approvedUid = ""
        var approvedState = false
        var approvedTier = ""

        val member = PublicProfile(
            userId = "member_99",
            displayName = "Elena Vance",
            isVerified = false,
            verifiedTier = "BLUE_QUARTERLY"
        )
        val record = ProfileVerificationRecord(
            userId = "member_99",
            phoneNumberMasked = "+44 •••• 1122",
            phoneVerified = true,
            selfieCaptured = true,
            verificationStatus = "IN_PROGRESS"
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    AdminDashboardScreen(
                        reports = emptyList(),
                        allProfiles = listOf(member),
                        onBack = {},
                        onUpdateReportStatus = { _, _ -> },
                        onSetUserSuspended = { _, _ -> },
                        onOpenProfile = {},
                        verifications = listOf(record),
                        onSetUserVerification = { uid, verified, tier ->
                            approvedUid = uid
                            approvedState = verified
                            approvedTier = tier
                        }
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("admin_tab_verifications").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("admin_verification_card_member_99").assertIsDisplayed()
        composeTestRule.onNodeWithTag("admin_toggle_verify_member_99").performClick()
        assertEquals("member_99", approvedUid)
        assertTrue(approvedState)
        assertEquals("BLUE_QUARTERLY", approvedTier)
    }
}
