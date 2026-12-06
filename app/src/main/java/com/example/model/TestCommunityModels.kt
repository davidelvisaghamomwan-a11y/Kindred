package com.example.model

enum class TestCommunityAutomationStatus(val raw: String, val displayLabel: String) {
    ACTIVE("ACTIVE", "Running"),
    PAUSED("PAUSED", "Paused"),
    STOPPED("STOPPED", "Stopped"),
    DELETING("DELETING", "Deleting");

    companion object {
        fun fromRaw(value: String?): TestCommunityAutomationStatus =
            entries.firstOrNull { it.raw.equals(value?.trim(), ignoreCase = true) } ?: STOPPED
    }
}

data class TestCommunitySummary(
    val communityId: String = DEFAULT_COMMUNITY_ID,
    val status: TestCommunityAutomationStatus = TestCommunityAutomationStatus.STOPPED,
    val targetAccountCount: Int = 50,
    val totalGeneratedAccounts: Int = 0,
    val activeAccountsCount: Int = 0,
    val totalPostsCount: Int = 0,
    val totalStoriesCount: Int = 0,
    val totalLikesCount: Int = 0,
    val totalCommentsCount: Int = 0,
    val totalRepliesCount: Int = 0,
    val totalFollowsCount: Int = 0,
    val totalConversationsCount: Int = 0,
    val totalMessagesCount: Int = 0,
    val totalErrorsCount: Int = 0,
    val lastActivityAtMs: Long = 0L,
    val lastRunId: String = ""
) {
    companion object {
        const val DEFAULT_COMMUNITY_ID = "global_test_community_v1"
        const val DELETE_CONFIRMATION_PHRASE = "DELETE TEST COMMUNITY"
    }
}

data class TestCommunityAccountSummary(
    val uid: String,
    val testCommunityId: String,
    val seedIndex: Int,
    val username: String,
    val displayName: String,
    val gender: String,
    val age: Int,
    val avatarUrl: String,
    val status: String,
    val postsCount: Int = 0,
    val storiesCount: Int = 0,
    val followsCount: Int = 0,
    val likesCount: Int = 0,
    val commentsCount: Int = 0,
    val messagesCount: Int = 0,
    val lastActiveAtMs: Long = 0L
) {
    fun toPublicProfilePreview(): PublicProfile = PublicProfile(
        userId = uid,
        displayName = displayName,
        age = age.toLong(),
        gender = gender,
        username = username,
        photoDataUrl = avatarUrl.takeIf { it.isNotBlank() },
        profilePhotos = listOfNotNull(avatarUrl.takeIf { it.isNotBlank() }),
        isVerified = false,
        verifiedTier = "",
        isTestAccount = true,
        testCommunityId = testCommunityId
    )
}

data class TestActivityLogEntry(
    val id: String,
    val actionType: String,
    val actorUid: String,
    val actorName: String,
    val summary: String,
    val status: String,
    val errorMessage: String = "",
    val createdAtMs: Long = 0L
)

data class TestDeletionJobSummary(
    val jobId: String,
    val scope: String,
    val status: String,
    val totalTargets: Int,
    val completedCount: Int,
    val failedCount: Int,
    val deletedDocsCount: Int,
    val deletedMediaCount: Int,
    val deletedAuthCount: Int,
    val errors: List<String> = emptyList(),
    val updatedAtMs: Long = 0L
)

data class TestCommunityOverview(
    val summary: TestCommunitySummary = TestCommunitySummary(),
    val accounts: List<TestCommunityAccountSummary> = emptyList(),
    val recentLogs: List<TestActivityLogEntry> = emptyList(),
    val recentDeletionJobs: List<TestDeletionJobSummary> = emptyList()
)

data class GenuineAnalyticsSummary(
    val genuineMembersCount: Int = 0,
    val testMembersExcludedCount: Int = 0,
    val genuineVerifiedMembersCount: Int = 0,
    val genuineFeedPostsCount: Int = 0,
    val genuineStoriesCount: Int = 0,
    val genuineFollowsCount: Int = 0,
    val genuinePostLikesCount: Int = 0
)
