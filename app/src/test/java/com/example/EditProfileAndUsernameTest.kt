package com.example

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.unit.dp
import com.example.model.PublicProfile
import com.example.ui.screens.EditProfileScreen
import com.example.ui.screens.ProfileScreen
import com.example.util.UsernameUtils
import com.example.util.UsernameValidationResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w412dp-h915dp-xxhdpi")
class EditProfileAndUsernameTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun usernameUtils_validatesFormatAndNormalizes() {
        assertEquals(UsernameValidationResult.Empty, UsernameUtils.validateFormat("   "))
        assertTrue(UsernameUtils.validateFormat("ab") is UsernameValidationResult.Invalid)
        assertTrue(UsernameUtils.validateFormat(".badname") is UsernameValidationResult.Invalid)
        assertTrue(UsernameUtils.validateFormat("badname.") is UsernameValidationResult.Invalid)
        assertTrue(UsernameUtils.validateFormat("bad..name") is UsernameValidationResult.Invalid)
        assertTrue(UsernameUtils.validateFormat("bad name!") is UsernameValidationResult.Invalid)
        assertEquals(
            UsernameValidationResult.Valid("alex.kindred_1"),
            UsernameUtils.validateFormat("  Alex.Kindred_1 ")
        )
    }

    @Test
    fun usernameUtils_enforcesThreeChangesPerMonthAndMonthlyReset() {
        val month = "2026-11"
        // Initial set from blank does not count against 3 monthly changes
        val initialSet = UsernameUtils.evaluateChange(
            rawUsername = "alex_0",
            existingUsername = "",
            existingMonth = "",
            existingCount = 0L,
            currentMonth = month
        ).getOrThrow()
        assertEquals("alex_0", initialSet.normalizedUsername)
        assertEquals(0L, initialSet.nextChangesInMonth)

        // 1st, 2nd, 3rd changes succeed
        val c1 = UsernameUtils.evaluateChange("alex_1", "alex_0", "", 0L, month).getOrThrow()
        assertEquals(1L, c1.nextChangesInMonth)
        val c2 = UsernameUtils.evaluateChange("alex_2", "alex_1", month, 1L, month).getOrThrow()
        assertEquals(2L, c2.nextChangesInMonth)
        val c3 = UsernameUtils.evaluateChange("alex_3", "alex_2", month, 2L, month).getOrThrow()
        assertEquals(3L, c3.nextChangesInMonth)

        // 4th change in same month fails
        val c4 = UsernameUtils.evaluateChange("alex_4", "alex_3", month, 3L, month)
        assertTrue(c4.isFailure)

        // Clearing an existing username is blocked
        val cleared = UsernameUtils.evaluateChange("", "alex_3", month, 1L, month)
        assertTrue(cleared.isFailure)

        // New month resets count back to 1 on change
        val nextMonth = UsernameUtils.evaluateChange("alex_4", "alex_3", month, 3L, "2026-12").getOrThrow()
        assertEquals("2026-12", nextMonth.nextMonthKey)
        assertEquals(1L, nextMonth.nextChangesInMonth)
    }

    @Test
    fun editProfileScreen_hasEmptyDefaultBioAndUsernameAndRemovesPageAndCategory() {
        val blankProfile = PublicProfile(userId = "u_1", displayName = "Alex")

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    EditProfileScreen(
                        myProfile = blankProfile,
                        defaultDisplayName = "Alex",
                        isBusy = false,
                        onBack = {},
                        onSaveChanges = { _, _, _, _, _ -> },
                        onStatusMessage = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()

        // Bio & Username must be completely empty by default with no fake defaults
        composeTestRule.onNodeWithTag("edit_bio_input").assertTextEquals("")
        composeTestRule.onNodeWithTag("edit_username_input").assertTextEquals("")
        composeTestRule.onAllNodesWithText("itzblackjezzy1").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("David Elvis Aghamomwan").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("per, don't fight battles that aren't yours.", substring = true)
            .assertCountEquals(0)

        // Page and Category options & Profile information heading must be completely removed
        composeTestRule.onAllNodesWithText("Profile information").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Page").assertCountEquals(0)
        composeTestRule.onAllNodesWithText("Category").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("edit_page_row").assertCountEquals(0)
        composeTestRule.onAllNodesWithTag("edit_category_row").assertCountEquals(0)

        // Minimal remaining fields are present
        composeTestRule.onNodeWithTag("edit_name_input").assertIsDisplayed()
        composeTestRule.onNodeWithTag("edit_pronouns_input").assertIsDisplayed()
        composeTestRule.onNodeWithTag("edit_link_row").assertIsDisplayed()
        composeTestRule.onAllNodesWithTag("edit_gender_row").assertCountEquals(0)
    }

    @Test
    fun editProfileScreen_blocksDuplicateUsernameAndUpdatesProfileImmediatelyOnSave() {
        val showEdit = mutableStateOf(true)
        val profileState = mutableStateOf(
            PublicProfile(
                userId = "u_1",
                displayName = "Alex Mercer",
                gender = "Man",
                bio = "",
                username = ""
            )
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    if (showEdit.value) {
                        EditProfileScreen(
                            myProfile = profileState.value,
                            defaultDisplayName = "Alex Mercer",
                            isBusy = false,
                            onBack = { showEdit.value = false },
                            onSaveChanges = { _, _, _, _, _ -> },
                            onCheckUsernameAvailable = { candidate ->
                                Result.success(candidate != "taken_user")
                            },
                            onSaveProfileChanges = { name, username, pronouns, bio, link, gender, _, _, onDone ->
                                profileState.value = profileState.value.copy(
                                    displayName = name,
                                    username = username,
                                    pronouns = pronouns,
                                    bio = bio,
                                    profileLink = link,
                                    gender = gender
                                )
                                onDone(true, null)
                                showEdit.value = false
                            },
                            onStatusMessage = {}
                        )
                    } else {
                        ProfileScreen(
                            currentUserId = "u_1",
                            userEmail = "alex@example.com",
                            defaultDisplayName = "Alex Mercer",
                            myProfile = profileState.value
                        )
                    }
                }
            }
        }

        composeTestRule.waitForIdle()

        // Try a taken username first -> blocked with error message
        composeTestRule.onNodeWithTag("edit_username_input").performTextReplacement("taken_user")
        composeTestRule.onNodeWithTag("edit_save_profile_button").performClick()
        composeTestRule.waitForIdle()

        assertTrue(showEdit.value)
        composeTestRule.onNodeWithTag("edit_profile_error_banner").assertIsDisplayed()

        // Enter a unique username and custom bio -> save -> ProfileScreen reflects both immediately
        composeTestRule.onNodeWithTag("edit_username_input").performTextReplacement("alex_unique")
        composeTestRule.onNodeWithTag("edit_bio_input").performTextReplacement("Builder & trail runner")
        composeTestRule.onNodeWithTag("edit_save_profile_button").performClick()
        composeTestRule.waitForIdle()

        assertEquals(false, showEdit.value)
        composeTestRule.onNodeWithText("alex_unique").assertIsDisplayed()
        composeTestRule.onNodeWithTag("profile_bio_text").assertTextEquals("Builder & trail runner")
    }

    @Test
    fun editProfileScreen_showsLimitReachedWhenThreeMonthlyChangesUsed() {
        val currentMonth = UsernameUtils.currentMonthKey()
        val maxedProfile = PublicProfile(
            userId = "u_1",
            displayName = "Alex Mercer",
            username = "alex_third",
            usernameChangeMonth = currentMonth,
            usernameChangesInMonth = 3L,
            bio = ""
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    EditProfileScreen(
                        myProfile = maxedProfile,
                        defaultDisplayName = "Alex Mercer",
                        isBusy = false,
                        onBack = {},
                        onSaveChanges = { _, _, _, _, _ -> },
                        onStatusMessage = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("edit_username_limit_hint")
            .assertTextEquals("Monthly username limit reached (3/3 used this month).")
    }

    @Test
    fun editProfileScreen_preservesUnsavedTextWhenProfilePhotoUpdates() {
        val profileState = mutableStateOf(
            PublicProfile(
                userId = "u_1",
                displayName = "Alex Mercer",
                username = "alex_m",
                bio = "Initial bio",
                photoDataUrl = "https://example.com/old.jpg",
                profilePhotos = listOf("https://example.com/old.jpg")
            )
        )

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    EditProfileScreen(
                        myProfile = profileState.value,
                        defaultDisplayName = "Alex Mercer",
                        isBusy = false,
                        onBack = {},
                        onSaveChanges = { _, _, _, _, _ -> },
                        onStatusMessage = {}
                    )
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("edit_bio_input").performTextReplacement("Unsaved draft bio")
        composeTestRule.waitForIdle()

        // Simulate immediate profile picture update flowing from ViewModel/Firestore
        profileState.value = profileState.value.copy(
            photoDataUrl = "https://example.com/new_avatar.jpg",
            profilePhotos = listOf("https://example.com/new_avatar.jpg")
        )
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("edit_bio_input").assertTextEquals("Unsaved draft bio")
    }

    @Test
    fun editProfileScreen_surfacesFailedSaveAndAllowsRetry() {
        val showEdit = mutableStateOf(true)
        var attempts = 0

        composeTestRule.setContent {
            MaterialTheme {
                Box(modifier = Modifier.size(412.dp, 915.dp)) {
                    if (showEdit.value) {
                        EditProfileScreen(
                            myProfile = PublicProfile(
                                userId = "u_1",
                                displayName = "Alex Mercer",
                                bio = "Old bio",
                                gender = "Man"
                            ),
                            defaultDisplayName = "Alex Mercer",
                            isBusy = false,
                            onBack = { showEdit.value = false },
                            onSaveChanges = { _, _, _, _, _ -> },
                            onSaveProfileChanges = { _, _, _, _, _, _, _, _, onDone ->
                                attempts++
                                onDone(false, "Your profile changes could not be saved. Please try again.")
                            },
                            onStatusMessage = {}
                        )
                    }
                }
            }
        }

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("edit_bio_input").performTextReplacement("New bio")
        composeTestRule.onNodeWithTag("edit_save_profile_button").performClick()
        composeTestRule.waitForIdle()

        // A failed write must not close the editor or claim success, and the save stays retryable.
        assertTrue(showEdit.value)
        composeTestRule.onNodeWithTag("edit_profile_error_banner").assertIsDisplayed()
        composeTestRule.onNodeWithText(
            "Your profile changes could not be saved. Please try again."
        ).assertIsDisplayed()

        composeTestRule.onNodeWithTag("edit_save_profile_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(2, attempts)
        assertTrue(showEdit.value)
    }
}
