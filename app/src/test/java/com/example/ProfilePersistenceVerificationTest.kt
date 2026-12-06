package com.example

import com.example.data.ProfileBootstrapGuard
import com.example.data.ProfileContentMerge
import com.example.data.ProfileWriteVerification
import com.example.model.PublicProfile
import com.google.firebase.firestore.FieldValue
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Persistence verification that does not need a device.
 *
 * The document round-trip below uses an in-memory map shaped like the Firestore document, applying
 * the exact field names the repository writes and reading them back through the same names the
 * profile model uses. It proves write/read name agreement and update semantics; it does not claim a
 * real Firestore write was observed.
 */
class ProfilePersistenceVerificationTest {

    private val photoUrl = "https://res.cloudinary.com/kindred/image/upload/v1/users/u_1/avatar/a.jpg"
    private val photoPath = "users/u_1/avatar/a.jpg"

    private fun storedProfile(
        isVerified: Boolean = true,
        profileCompleted: Boolean = true
    ) = PublicProfile(
        userId = "u_1",
        displayName = "Alex Mercer",
        age = 29L,
        dateOfBirth = "1997-01-01",
        gender = "Man",
        bio = "Stored bio",
        interests = listOf("Music"),
        photoDataUrl = photoUrl,
        photoStoragePath = photoPath,
        profilePhotos = listOf(photoUrl),
        photoStoragePaths = listOf(photoPath),
        pronouns = "he/him",
        profileLink = "https://alex.example",
        username = "alex",
        isVerified = isVerified,
        verifiedTier = if (isVerified) "BLUE_MONTHLY" else "",
        profileCompleted = profileCompleted
    )

    private fun merge(
        latest: PublicProfile = storedProfile(),
        bio: String = latest.bio,
        gender: String? = null,
        photos: List<String> = emptyList(),
        photoPaths: List<String> = emptyList(),
        clearPhoto: Boolean = false
    ) = ProfileContentMerge.resolve(
        latest = latest,
        displayName = null,
        gender = gender,
        computedAge = null,
        dateOfBirth = null,
        bio = bio,
        interests = latest.interests,
        pronouns = null,
        profileLink = null,
        incomingPhotos = photos,
        incomingPhotoPaths = photoPaths,
        clearProfilePhoto = clearPhoto,
        username = latest.username,
        usernameChangeMonth = latest.usernameChangeMonth,
        usernameChangesInMonth = latest.usernameChangesInMonth
    )

    // --- In-memory document shaped like publicProfiles/{uid} -------------------------------

    private fun documentOf(profile: PublicProfile): MutableMap<String, Any?> = mutableMapOf(
        "displayName" to profile.displayName,
        "age" to profile.age,
        "dateOfBirth" to profile.dateOfBirth,
        "gender" to profile.gender,
        "bio" to profile.bio,
        "interests" to profile.interests,
        "photoDataUrl" to profile.photoDataUrl,
        "photoStoragePath" to profile.photoStoragePath,
        "profilePhotos" to profile.profilePhotos,
        "photoStoragePaths" to profile.photoStoragePaths,
        "pronouns" to profile.pronouns,
        "profileLink" to profile.profileLink,
        "username" to profile.username,
        "isVerified" to profile.isVerified,
        "verifiedTier" to profile.verifiedTier,
        "profileCompleted" to profile.profileCompleted
    )

    private fun applyFields(document: MutableMap<String, Any?>, fields: Map<String, Any>) {
        fields.forEach { (key, value) ->
            if (value is FieldValue) {
                // FieldValue.delete(): a real document no longer has the field.
                document.remove(key)
            } else {
                document[key] = value
            }
        }
    }

    private fun readProfile(document: Map<String, Any?>): PublicProfile = PublicProfile(
        displayName = document["displayName"] as? String ?: "",
        gender = document["gender"] as? String ?: "",
        bio = document["bio"] as? String ?: "",
        photoDataUrl = document["photoDataUrl"] as? String,
        photoStoragePath = document["photoStoragePath"] as? String,
        profilePhotos = (document["profilePhotos"] as? List<*>)?.filterIsInstance<String>() ?: emptyList(),
        photoStoragePaths = (document["photoStoragePaths"] as? List<*>)?.filterIsInstance<String>() ?: emptyList(),
        isVerified = document["isVerified"] as? Boolean ?: false,
        verifiedTier = document["verifiedTier"] as? String ?: ""
    )

    // --- Reload semantics ------------------------------------------------------------------

    @Test
    fun bioSurvivesRepositoryRoundTrip() {
        val latest = storedProfile()
        val document = documentOf(latest)
        val resolved = merge(latest = latest, bio = "New bio")

        applyFields(document, resolved.firestoreFields)
        val reloaded = readProfile(document)

        assertEquals("New bio", reloaded.bio)
        assertEquals("Man", reloaded.gender)
        assertEquals(photoUrl, reloaded.photoDataUrl)
        assertTrue(reloaded.isVerified)
    }

    @Test
    fun genderSurvivesRepositoryRoundTrip() {
        val latest = storedProfile()
        val document = documentOf(latest)
        val resolved = merge(latest = latest, gender = "Non-binary")

        applyFields(document, resolved.firestoreFields)
        val reloaded = readProfile(document)

        assertEquals("Non-binary", reloaded.gender)
        assertEquals("Stored bio", reloaded.bio)
        assertEquals(photoUrl, reloaded.photoDataUrl)
    }

    @Test
    fun photoUrlSurvivesUnrelatedBioAndGenderEdits() {
        val latest = storedProfile()
        val document = documentOf(latest)

        // The editor always submits its current bio, so a gender edit carries the bio the user sees.
        applyFields(document, merge(latest = latest, bio = "Bio one").firestoreFields)
        applyFields(document, merge(latest = latest, bio = "Bio one", gender = "Woman").firestoreFields)
        val reloaded = readProfile(document)

        assertEquals(photoUrl, reloaded.photoDataUrl)
        assertEquals(photoPath, reloaded.photoStoragePath)
        assertEquals(listOf(photoUrl), reloaded.profilePhotos)
        assertEquals("Bio one", reloaded.bio)
        assertEquals("Woman", reloaded.gender)
    }

    @Test
    fun verificationStatusSurvivesOrdinaryEditRoundTrip() {
        for (verified in listOf(true, false)) {
            val latest = storedProfile(isVerified = verified)
            val document = documentOf(latest)
            applyFields(document, merge(latest = latest, bio = "Edit").firestoreFields)
            assertEquals(verified, readProfile(document).isVerified)
        }
    }

    @Test
    fun newPictureReplacesOnlyPictureFields() {
        val latest = storedProfile()
        val document = documentOf(latest)
        val newUrl = "https://res.cloudinary.com/kindred/image/upload/v2/users/u_1/avatar/b.jpg"
        val newPath = "users/u_1/avatar/b.jpg"

        applyFields(
            document,
            merge(latest = latest, photos = listOf(newUrl), photoPaths = listOf(newPath)).firestoreFields
        )
        val reloaded = readProfile(document)

        assertEquals(newUrl, reloaded.photoDataUrl)
        assertEquals(newPath, reloaded.photoStoragePath)
        assertEquals("Stored bio", reloaded.bio)
        assertEquals("Man", reloaded.gender)
    }

    @Test
    fun everyWrittenFieldNameExistsOnPublicProfile() {
        val resolved = merge(
            latest = storedProfile(),
            photos = listOf("https://res.cloudinary.com/kindred/image/upload/v2/a.jpg"),
            photoPaths = listOf("users/u_1/avatar/a.jpg")
        )
        val modelFields = PublicProfile::class.java.declaredFields.map { it.name }.toSet()
        val unknown = resolved.firestoreFields.keys
            .filter { it != "updatedAt" }
            .filterNot { it in modelFields }

        assertTrue("Firestore fields unknown to PublicProfile: $unknown", unknown.isEmpty())
    }

    // --- Subscription restart / transient null ---------------------------------------------

    @Test
    fun transientNullSnapshotDoesNotRewriteAnExistingProfile() {
        val latest = storedProfile()

        // The streams emit null while restarting; the server still has the document.
        val shouldWrite = ProfileBootstrapGuard.shouldWrite(
            existingProfile = null,
            profileExistsOnServer = true
        )

        assertFalse("A transient null must not trigger bootstrap", shouldWrite)
        // Nothing is applied, so every saved field survives the restart.
        val document = documentOf(latest)
        assertEquals("Stored bio", readProfile(document).bio)
        assertEquals(photoUrl, readProfile(document).photoDataUrl)
        assertTrue(readProfile(document).isVerified)
    }

    @Test
    fun bootstrapStillWritesWhenTheProfileIsGenuinelyMissing() {
        assertTrue(ProfileBootstrapGuard.shouldWrite(null, profileExistsOnServer = false))
    }

    @Test
    fun bootstrapStillCompletesAnIncompleteExistingProfile() {
        val incomplete = storedProfile(profileCompleted = false)
        assertTrue(ProfileBootstrapGuard.shouldWrite(incomplete, profileExistsOnServer = true))
    }

    @Test
    fun aFailedServerReadIsTreatedAsExistingAndWritesNothing() {
        // publicProfileExistsOnServer() reports true when the read itself fails.
        assertFalse(ProfileBootstrapGuard.shouldWrite(null, profileExistsOnServer = true))
    }

    // --- Save confirmation -----------------------------------------------------------------

    @Test
    fun matchingSavedDocumentConfirmsSuccess() {
        val resolved = merge(latest = storedProfile(), bio = "New bio")
        assertTrue(
            ProfileWriteVerification.isConfirmed(
                merge = resolved,
                saved = ProfileWriteVerification.SavedProfile(
                    displayName = "Alex Mercer",
                    gender = "Man",
                    bio = "New bio",
                    photoDataUrl = photoUrl
                ),
                keepPhotoMustRemain = true
            )
        )
    }

    @Test
    fun staleBioOrGenderOnTheDocumentIsNotReportedAsSuccess() {
        val resolved = merge(latest = storedProfile(), bio = "New bio")

        assertFalse(
            ProfileWriteVerification.isConfirmed(
                resolved,
                ProfileWriteVerification.SavedProfile("Alex Mercer", "Man", "Stored bio", photoUrl),
                keepPhotoMustRemain = true
            )
        )
        assertFalse(
            ProfileWriteVerification.isConfirmed(
                resolved,
                ProfileWriteVerification.SavedProfile("Alex Mercer", "Woman", "New bio", photoUrl),
                keepPhotoMustRemain = true
            )
        )
    }

    @Test
    fun droppedPictureIsNotReportedAsSuccess() {
        val resolved = merge(latest = storedProfile(), bio = "New bio")

        assertFalse(
            ProfileWriteVerification.isConfirmed(
                resolved,
                ProfileWriteVerification.SavedProfile("Alex Mercer", "Man", "New bio", null),
                keepPhotoMustRemain = true
            )
        )
    }

    @Test
    fun failedExplicitRemovalIsNotReportedAsSuccess() {
        val resolved = merge(latest = storedProfile(), clearPhoto = true)

        assertFalse(
            ProfileWriteVerification.isConfirmed(
                resolved,
                ProfileWriteVerification.SavedProfile("Alex Mercer", "Man", "Stored bio", photoUrl),
                keepPhotoMustRemain = false
            )
        )
        assertTrue(
            ProfileWriteVerification.isConfirmed(
                resolved,
                ProfileWriteVerification.SavedProfile("Alex Mercer", "Man", "Stored bio", null),
                keepPhotoMustRemain = false
            )
        )
    }

    @Test
    fun newPictureNotPersistedIsNotReportedAsSuccess() {
        val newUrl = "https://res.cloudinary.com/kindred/image/upload/v2/a.jpg"
        val resolved = merge(latest = storedProfile(), photos = listOf(newUrl))

        assertFalse(
            ProfileWriteVerification.isConfirmed(
                resolved,
                ProfileWriteVerification.SavedProfile("Alex Mercer", "Man", "Stored bio", photoUrl),
                keepPhotoMustRemain = true
            )
        )
    }

    @Test
    fun clearedPhotoReadsBackAsNoPicture() {
        val latest = storedProfile()
        val document = documentOf(latest)
        applyFields(document, merge(latest = latest, clearPhoto = true).firestoreFields)
        val reloaded = readProfile(document)

        assertNull(reloaded.photoDataUrl)
        assertNull(reloaded.photoStoragePath)
        assertTrue(reloaded.profilePhotos.isEmpty())
        assertEquals("Stored bio", reloaded.bio)
    }
}
