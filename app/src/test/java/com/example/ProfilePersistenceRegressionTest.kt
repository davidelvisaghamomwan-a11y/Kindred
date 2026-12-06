package com.example

import com.example.data.ProfileContentMerge
import com.example.model.PublicProfile
import com.google.firebase.firestore.FieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Regression coverage for the Edit Profile persistence bug: an ordinary save must write exactly the
 * edited fields, keep everything else (including the active Cloudinary picture), and never touch
 * verification.
 */
class ProfilePersistenceRegressionTest {

    private val photoUrl = "https://res.cloudinary.com/kindred/image/upload/v1/users/u_1/avatar/a.jpg"
    private val photoPath = "users/u_1/avatar/a.jpg"

    private fun storedProfile(
        bio: String = "Old bio",
        gender: String = "Man",
        isVerified: Boolean = true,
        tier: String = "BLUE_MONTHLY"
    ) = PublicProfile(
        userId = "u_1",
        displayName = "Alex Mercer",
        age = 29L,
        dateOfBirth = "1997-01-01",
        gender = gender,
        bio = bio,
        interests = listOf("Music", "Running"),
        photoDataUrl = photoUrl,
        photoStoragePath = photoPath,
        profilePhotos = listOf(photoUrl),
        photoStoragePaths = listOf(photoPath),
        pronouns = "he/him",
        profileLink = "https://alex.example",
        username = "alex",
        usernameChangeMonth = "2026-12",
        usernameChangesInMonth = 1L,
        isVerified = isVerified,
        verifiedTier = tier
    )

    private fun resolve(
        latest: PublicProfile = storedProfile(),
        displayName: String? = null,
        gender: String? = null,
        age: Int? = null,
        bio: String = latest.bio,
        interests: List<String> = latest.interests,
        photos: List<String> = emptyList(),
        photoPaths: List<String> = emptyList(),
        clearPhoto: Boolean = false
    ) = ProfileContentMerge.resolve(
        latest = latest,
        displayName = displayName,
        gender = gender,
        computedAge = age,
        dateOfBirth = null,
        bio = bio,
        interests = interests,
        pronouns = null,
        profileLink = null,
        incomingPhotos = photos,
        incomingPhotoPaths = photoPaths,
        clearProfilePhoto = clearPhoto,
        username = latest.username,
        usernameChangeMonth = latest.usernameChangeMonth,
        usernameChangesInMonth = latest.usernameChangesInMonth
    )

    @Test
    fun saveBio_reloadsNewBioAndKeepsEverythingElse() {
        val latest = storedProfile()
        val merge = resolve(latest = latest, bio = "Trail runner and builder")

        assertEquals("Trail runner and builder", merge.firestoreFields["bio"])
        assertEquals("Trail runner and builder", merge.bio)
        // Fields the editor did not change are written with their stored value, not a default.
        assertEquals("Man", merge.firestoreFields["gender"])
        assertEquals(29L, merge.firestoreFields["age"])
        assertEquals("he/him", merge.firestoreFields["pronouns"])
        assertEquals("https://alex.example", merge.firestoreFields["profileLink"])
        assertEquals("1997-01-01", merge.firestoreFields["dateOfBirth"])
        assertEquals(listOf("Music", "Running"), merge.firestoreFields["interests"])
    }

    @Test
    fun saveGender_reloadsNewGenderAndKeepsBio() {
        val merge = resolve(latest = storedProfile(), gender = "Non-binary")

        assertEquals("Non-binary", merge.firestoreFields["gender"])
        assertEquals("Old bio", merge.firestoreFields["bio"])
        assertNull(merge.photoUrl)
    }

    @Test
    fun saveNewPicture_writesCloudinaryUrlToTheSameFieldsTheProfileReads() {
        val newUrl = "https://res.cloudinary.com/kindred/image/upload/v2/users/u_1/avatar/b.jpg"
        val newPath = "users/u_1/avatar/b.jpg"
        val merge = resolve(photos = listOf(newUrl), photoPaths = listOf(newPath))

        assertEquals(newUrl, merge.firestoreFields["photoDataUrl"])
        assertEquals(listOf(newUrl), merge.firestoreFields["profilePhotos"])
        assertEquals(newPath, merge.firestoreFields["photoStoragePath"])
        assertEquals(listOf(newPath), merge.firestoreFields["photoStoragePaths"])
        assertEquals(newUrl, merge.effectivePhotoUrl)
    }

    @Test
    fun editBioWithoutNewPicture_neverDeletesTheActivePhoto() {
        val merge = resolve(latest = storedProfile(), bio = "New bio")

        assertFalse(merge.clearsPhoto)
        assertFalse(merge.firestoreFields.containsKey("photoDataUrl"))
        assertFalse(merge.firestoreFields.containsKey("photoStoragePath"))
        assertFalse(merge.firestoreFields.containsKey("profilePhotos"))
        assertFalse(merge.firestoreFields.containsKey("photoStoragePaths"))
        assertEquals(photoUrl, merge.effectivePhotoUrl)
        assertEquals(photoUrl, merge.effectivePhotos.single())
    }

    @Test
    fun editGenderWithoutBio_keepsTheStoredBio() {
        val merge = resolve(latest = storedProfile(bio = "Kept bio"), gender = "Woman")

        assertEquals("Woman", merge.firestoreFields["gender"])
        assertEquals("Kept bio", merge.firestoreFields["bio"])
    }

    @Test
    fun ordinaryEditsNeverWriteVerificationFields() {
        for (verified in listOf(true, false)) {
            val merge = resolve(latest = storedProfile(isVerified = verified), bio = "Edit")
            assertFalse(merge.firestoreFields.containsKey("isVerified"))
            assertFalse(merge.firestoreFields.containsKey("verifiedTier"))
        }
    }

    @Test
    fun explicitRemoval_writesDeleteSentinelsForThePictureOnly() {
        val merge = resolve(latest = storedProfile(), clearPhoto = true)

        assertTrue(merge.clearsPhoto)
        assertTrue(merge.firestoreFields["photoDataUrl"] is FieldValue)
        assertTrue(merge.firestoreFields["photoStoragePath"] is FieldValue)
        assertEquals(emptyList<String>(), merge.firestoreFields["profilePhotos"])
        assertNull(merge.effectivePhotoUrl)
        // Removal must not affect the verification badge.
        assertFalse(merge.firestoreFields.containsKey("isVerified"))
    }

    @Test
    fun partialEdit_keepsFieldsThatWereNotPassed() {
        val latest = storedProfile()
        val merge = resolve(latest = latest, displayName = null)

        assertEquals(latest.displayName, merge.displayName)
        assertEquals(latest.age, merge.age)
        assertEquals(latest.gender, merge.gender)
    }

    @Test
    fun blankInterestsFromAnUnresolvedProfile_doNotClearStoredInterests() {
        val merge = resolve(latest = storedProfile(), interests = emptyList())

        assertEquals(listOf("Music", "Running"), merge.firestoreFields["interests"])
    }

    @Test
    fun blankDisplayName_neverOverwritesSavedValues() {
        val merge = resolve(latest = storedProfile(), displayName = "   ")

        assertEquals("Alex Mercer", merge.displayName)
    }
}
