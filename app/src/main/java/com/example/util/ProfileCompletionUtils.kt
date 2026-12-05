package com.example.util

import com.example.model.PublicProfile

data class ProfileCompletionSummary(
    val percentage: Int,
    val missingSteps: List<String>
)

object ProfileCompletionUtils {
    fun calculate(
        profile: PublicProfile?,
        videoCount: Int = 0
    ): ProfileCompletionSummary {
        if (profile == null) {
            return ProfileCompletionSummary(
                percentage = 0,
                missingSteps = listOf("Save basic details", "Add a bio", "Upload profile photos", "Pick interests")
            )
        }
        var score = 0
        val missing = mutableListOf<String>()

        if (profile.displayName.trim().length >= 2 && profile.age in 18..99 && profile.gender.isNotBlank()) {
            score += 20
        } else {
            missing += "Complete basic info"
        }

        if (profile.bio.trim().length >= 20) {
            score += 15
        } else {
            missing += "Write a bio (20+ chars)"
        }

        if (profile.cityLabel.trim().isNotBlank() && profile.country.trim().isNotBlank()) {
            score += 15
        } else {
            missing += "Set city and country"
        }

        val interestCount = profile.interests.size
        when {
            interestCount >= 3 -> score += 15
            interestCount >= 1 -> {
                score += 8
                missing += "Add ${3 - interestCount} more interests"
            }
            else -> missing += "Pick at least 3 interests"
        }

        val photoCount = profile.activeProfilePhotos().size
        if (photoCount >= 1) {
            score += 25
        } else {
            missing += "Upload a profile picture"
        }

        if (videoCount > 0) {
            score += 10
        } else {
            missing += "Add a showcase video clip"
        }

        return ProfileCompletionSummary(
            percentage = score.coerceIn(0, 100),
            missingSteps = missing
        )
    }

    fun canViewerSeeSection(
        visibility: String,
        isOwner: Boolean,
        isFollowing: Boolean = false,
        isFriend: Boolean = false,
        isMatch: Boolean = false
    ): Boolean {
        if (isOwner) return true
        return when (visibility.uppercase()) {
            "FOLLOWERS_ONLY", "FRIENDS_ONLY" -> isFollowing || isFriend
            "MATCHES_AND_FRIENDS" -> isFollowing || isFriend || isMatch
            else -> true
        }
    }

    fun canViewerSeeProfilePost(
        authorProfile: PublicProfile?,
        postMediaType: String,
        viewerId: String,
        isFollowing: Boolean,
        isFriend: Boolean = false,
        isMatch: Boolean = false
    ): Boolean {
        if (authorProfile == null) return false
        val isOwner = viewerId.isNotBlank() && authorProfile.userId == viewerId
        if (authorProfile.suspended && !isOwner) return false
        // A private account is follower-only even if the viewer is a friend/match, so friendship
        // and match flags must not reach the section check for a private profile.
        val isPrivateAccount = authorProfile.isPrivateAccount()
        val visibility = if (isPrivateAccount) {
            com.example.model.VisibilityLevel.FOLLOWERS_ONLY
        } else if (postMediaType.equals("VIDEO", ignoreCase = true)) {
            authorProfile.videosVisibility
        } else {
            authorProfile.photosVisibility
        }
        return canViewerSeeSection(
            visibility = visibility,
            isOwner = isOwner,
            isFollowing = isFollowing,
            isFriend = isFriend && !isPrivateAccount,
            isMatch = isMatch && !isPrivateAccount
        )
    }

    fun canViewerSeeProfileReel(
        authorProfile: PublicProfile?,
        viewerId: String,
        isFollowing: Boolean,
        isFriend: Boolean = false,
        isMatch: Boolean = false
    ): Boolean {
        if (authorProfile == null) return false
        val isOwner = viewerId.isNotBlank() && authorProfile.userId == viewerId
        if (authorProfile.suspended && !isOwner) return false
        val isPrivateAccount = authorProfile.isPrivateAccount()
        return canViewerSeeSection(
            visibility = if (isPrivateAccount) {
                com.example.model.VisibilityLevel.FOLLOWERS_ONLY
            } else {
                authorProfile.videosVisibility
            },
            isOwner = isOwner,
            isFollowing = isFollowing,
            isFriend = isFriend && !isPrivateAccount,
            isMatch = isMatch
        )
    }

    fun canViewerSeeStory(
        authorProfile: PublicProfile?,
        viewerId: String,
        isFollowing: Boolean,
        isFriend: Boolean = false,
        isMatch: Boolean = false
    ): Boolean {
        if (authorProfile == null) return true
        val isOwner = viewerId.isNotBlank() && authorProfile.userId == viewerId
        if (authorProfile.suspended && !isOwner) return false
        val isPrivateAccount = authorProfile.isPrivateAccount()
        val restrictive = if (isPrivateAccount) {
            com.example.model.VisibilityLevel.FOLLOWERS_ONLY
        } else {
            authorProfile.photosVisibility
        }
        return canViewerSeeSection(
            visibility = restrictive,
            isOwner = isOwner,
            isFollowing = isFollowing,
            isFriend = isFriend && !isPrivateAccount,
            isMatch = isMatch && !isPrivateAccount
        )
    }
}
