package com.example.data

import com.example.model.PublicProfile
import com.example.util.ProfilePhotoAudit
import com.example.util.UsernameUtils
import com.google.firebase.firestore.FieldValue

/**
 * Resolves the Firestore fields an Edit Profile save should write.
 *
 * Keeping this pure makes the persistence rules regression-testable without a live Firestore
 * instance:
 *  - a field the user edited is written from the editor;
 *  - a field the editor did not touch keeps the value already stored;
 *  - the active profile picture only changes when a new picture is supplied or removal is explicit,
 *    so an unrelated save can never erase the saved Cloudinary URL;
 *  - verification fields (`isVerified`, `verifiedTier`) are never written here, so an ordinary edit
 *    can neither grant nor revoke a badge.
 */
object ProfileContentMerge {

    data class Resolved(
        val displayName: String,
        val gender: String,
        val age: Long,
        val bio: String,
        val interests: List<String>,
        val dateOfBirth: String,
        val pronouns: String,
        val profileLink: String,
        val username: String,
        val usernameChangeMonth: String,
        val usernameChangesInMonth: Long,
        val photoUrl: String?,
        val photoStoragePath: String?,
        val clearsPhoto: Boolean,
        val effectivePhotoUrl: String?,
        val effectivePhotoStoragePath: String?,
        val effectivePhotos: List<String>,
        val effectivePhotoStoragePaths: List<String>,
        val firestoreFields: Map<String, Any>
    )

    fun resolve(
        latest: PublicProfile,
        displayName: String?,
        gender: String?,
        computedAge: Int?,
        dateOfBirth: String?,
        bio: String,
        interests: List<String>,
        pronouns: String?,
        profileLink: String?,
        incomingPhotos: List<String>,
        incomingPhotoPaths: List<String>,
        clearProfilePhoto: Boolean,
        username: String,
        usernameChangeMonth: String,
        usernameChangesInMonth: Long
    ): Resolved {
        val nextName = displayName?.trim()?.take(40)?.takeIf { it.length >= 2 }
            ?: latest.displayName
        val nextGender = UsernameUtils.normalizeGender(gender ?: latest.gender, latest.gender)
        val nextAge = computedAge?.takeIf { it in 18..99 }?.toLong() ?: latest.age
        val nextBio = bio.trim().take(400)
        val nextInterests = interests
            .map { it.trim().take(40) }
            .filter { it.isNotBlank() }
            .distinct()
            .take(12)
            // An empty list means the caller had no profile data to send (a transient unresolved
            // profile); it is not a request to clear stored interests.
            .ifEmpty { latest.interests }
        val nextDob = dateOfBirth?.trim()?.take(16)?.takeIf { it.isNotBlank() }
            ?: latest.dateOfBirth
        val nextPronouns = pronouns?.trim()?.take(30) ?: latest.pronouns
        val nextLink = profileLink?.trim()?.take(200) ?: latest.profileLink

        val storedUrl = ProfilePhotoAudit.resolveActiveProfilePhoto(latest)
        val requestedUrl = incomingPhotos.map { it.trim() }.firstOrNull { it.isNotBlank() }
        val requestedPath = if (requestedUrl == null) {
            null
        } else {
            incomingPhotoPaths.getOrNull(0)?.trim()?.takeIf { it.isNotBlank() }
        }
        val clearsPhoto = clearProfilePhoto && requestedUrl == null
        val resolvedUrl = if (clearsPhoto) null else requestedUrl ?: storedUrl
        val resolvedPath = when {
            clearsPhoto -> null
            requestedUrl != null -> requestedPath
            else -> latest.photoStoragePath?.trim()?.takeIf { it.isNotBlank() }
                ?: latest.photoStoragePaths.firstOrNull()?.trim()?.takeIf { it.isNotBlank() }
        }

        val fields = mutableMapOf<String, Any>(
            "displayName" to nextName,
            "username" to username,
            "usernameChangeMonth" to usernameChangeMonth,
            "usernameChangesInMonth" to usernameChangesInMonth,
            "pronouns" to nextPronouns,
            "profileLink" to nextLink,
            "age" to nextAge,
            "gender" to nextGender,
            "bio" to nextBio,
            "interests" to nextInterests,
            "profileCompleted" to true,
            "updatedAt" to FieldValue.serverTimestamp()
        )
        if (nextDob.isNotBlank()) {
            fields["dateOfBirth"] = nextDob
        }

        when {
            requestedUrl != null -> {
                fields["photoDataUrl"] = requestedUrl
                fields["profilePhotos"] = listOf(requestedUrl)
                fields["photoStoragePaths"] = listOfNotNull(resolvedPath)
                if (resolvedPath != null) {
                    fields["photoStoragePath"] = resolvedPath
                }
            }
            clearsPhoto -> {
                if (!latest.photoDataUrl.isNullOrBlank()) {
                    fields["photoDataUrl"] = FieldValue.delete()
                }
                if (!latest.photoStoragePath.isNullOrBlank()) {
                    fields["photoStoragePath"] = FieldValue.delete()
                }
                fields["profilePhotos"] = emptyList<String>()
                fields["photoStoragePaths"] = emptyList<String>()
            }
            else -> Unit // Keep the saved picture untouched.
        }

        val effectivePhotos = if (resolvedUrl == null) emptyList() else listOf(resolvedUrl)
        val effectivePaths = if (resolvedPath == null) emptyList() else listOf(resolvedPath)

        return Resolved(
            displayName = nextName,
            gender = nextGender,
            age = nextAge,
            bio = nextBio,
            interests = nextInterests,
            dateOfBirth = nextDob,
            pronouns = nextPronouns,
            profileLink = nextLink,
            username = username,
            usernameChangeMonth = usernameChangeMonth,
            usernameChangesInMonth = usernameChangesInMonth,
            photoUrl = requestedUrl,
            photoStoragePath = requestedPath,
            clearsPhoto = clearsPhoto,
            effectivePhotoUrl = resolvedUrl,
            effectivePhotoStoragePath = resolvedPath,
            effectivePhotos = effectivePhotos,
            effectivePhotoStoragePaths = effectivePaths,
            firestoreFields = fields
        )
    }
}

/**
 * Confirms that a saved profile document really holds the content a save intended to write.
 *
 * Used after the transaction commit so a save can only report success when Firestore confirms the
 * new bio, gender and picture. Pure so every failure mode is unit-testable.
 */
object ProfileWriteVerification {

    data class SavedProfile(
        val displayName: String?,
        val gender: String?,
        val bio: String?,
        val photoDataUrl: String?
    )

    fun isConfirmed(
        merge: ProfileContentMerge.Resolved,
        saved: SavedProfile,
        keepPhotoMustRemain: Boolean
    ): Boolean {
        if (saved.displayName != merge.displayName) return false
        if (saved.gender != merge.gender) return false
        if (saved.bio != merge.bio) return false
        return when {
            merge.clearsPhoto -> saved.photoDataUrl.isNullOrBlank()
            merge.photoUrl != null -> saved.photoDataUrl?.trim() == merge.photoUrl
            keepPhotoMustRemain -> !saved.photoDataUrl.isNullOrBlank()
            else -> true
        }
    }
}
