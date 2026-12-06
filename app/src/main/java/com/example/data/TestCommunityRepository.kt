package com.example.data

import com.example.model.TestActivityLogEntry
import com.example.model.TestCommunityAccountSummary
import com.example.model.TestCommunityAutomationStatus
import com.example.model.TestCommunityOverview
import com.example.model.TestCommunitySummary
import com.example.model.TestDeletionJobSummary
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

class TestCommunityRepository(
    private val baseUrlProvider: () -> String = { KindredMediaConfig.defaultBaseUrl() },
    private val idTokenProvider: suspend (forceRefresh: Boolean) -> String? = { forceRefresh ->
        FirebaseAuth.getInstance().currentUser?.getIdToken(forceRefresh)?.await()?.token
    },
    private val httpClient: OkHttpClient = KindredMediaApiClient.defaultOkHttpClient()
) {
    suspend fun fetchOverview(
        communityId: String = TestCommunitySummary.DEFAULT_COMMUNITY_ID
    ): Result<TestCommunityOverview> = withContext(Dispatchers.IO) {
        executeAdminJsonRequest(
            method = "GET",
            path = "/admin/test-community/overview?communityId=$communityId",
            bodyJson = null
        ).map { json -> parseOverview(json, communityId) }
    }

    suspend fun generateCommunity(
        communityId: String = TestCommunitySummary.DEFAULT_COMMUNITY_ID,
        seedInitialActivity: Boolean = true
    ): Result<Pair<Int, Int>> = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("communityId", communityId)
            .put("seedInitialActivity", seedInitialActivity)
        executeAdminJsonRequest(
            method = "POST",
            path = "/admin/test-community/generate",
            bodyJson = payload
        ).map { json ->
            json.optInt("createdCount", 0) to json.optInt("totalAccounts", 0)
        }
    }

    suspend fun controlAutomation(
        action: String,
        communityId: String = TestCommunitySummary.DEFAULT_COMMUNITY_ID,
        maxActions: Int = 6
    ): Result<JSONObject> = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("action", action)
            .put("communityId", communityId)
            .put("maxActions", maxActions)
        executeAdminJsonRequest(
            method = "POST",
            path = "/admin/test-community/control",
            bodyJson = payload
        )
    }

    suspend fun deleteSelectedAccounts(
        uids: List<String>,
        communityId: String = TestCommunitySummary.DEFAULT_COMMUNITY_ID
    ): Result<TestDeletionJobSummary> = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("communityId", communityId)
            .put("uids", JSONArray(uids))
        executeAdminJsonRequest(
            method = "POST",
            path = "/admin/test-community/delete-accounts",
            bodyJson = payload
        ).map { json ->
            parseDeletionJob(json.optJSONObject("report") ?: JSONObject())
        }
    }

    suspend fun deleteCommunity(
        confirmationText: String,
        communityId: String = TestCommunitySummary.DEFAULT_COMMUNITY_ID,
        resumeJobId: String? = null
    ): Result<TestDeletionJobSummary> = withContext(Dispatchers.IO) {
        val payload = JSONObject()
            .put("confirmation", confirmationText.trim())
            .put("communityId", communityId)
        if (!resumeJobId.isNullOrBlank()) {
            payload.put("resumeJobId", resumeJobId.trim())
        }
        executeAdminJsonRequest(
            method = "POST",
            path = "/admin/test-community/delete-community",
            bodyJson = payload
        ).map { json ->
            parseDeletionJob(json.optJSONObject("report") ?: JSONObject())
        }
    }

    private suspend fun executeAdminJsonRequest(
        method: String,
        path: String,
        bodyJson: JSONObject?
    ): Result<JSONObject> {
        val baseUrl = baseUrlProvider().trim().trimEnd('/')
        if (!KindredMediaConfig.isConfiguredWorkerUrl(baseUrl)) {
            return Result.failure(IllegalStateException("Cloudflare Worker URL is not configured."))
        }
        val endpoint = KindredMediaConfig.buildEndpoint(baseUrl, path)

        return try {
            var forceRefresh = false
            var lastError: Exception? = null
            for (attempt in 1..2) {
                val token = idTokenProvider(forceRefresh)?.trim().orEmpty()
                forceRefresh = false
                if (token.isBlank()) {
                    return Result.failure(SecurityException("Sign in as moderator before managing the Test Community."))
                }

                val reqBuilder = Request.Builder()
                    .url(endpoint)
                    .header("Authorization", "Bearer $token")
                    .header("Accept", "application/json")
                if (method == "POST") {
                    val body = (bodyJson?.toString() ?: "{}").toRequestBody(JSON_MEDIA_TYPE)
                    reqBuilder.post(body)
                } else {
                    reqBuilder.get()
                }

                httpClient.newCall(reqBuilder.build()).execute().use { response ->
                    val rawBody = response.body?.string().orEmpty()
                    if (response.isSuccessful) {
                        val parsed = runCatching { JSONObject(rawBody) }.getOrNull()
                            ?: throw IOException("Invalid JSON response from Worker.")
                        return Result.success(parsed)
                    }
                    if (response.code == 401 && attempt == 1) {
                        forceRefresh = true
                        return@use
                    }
                    val parsedErr = runCatching { JSONObject(rawBody) }.getOrNull()
                    val msg = parsedErr?.optString("message")?.takeIf { it.isNotBlank() }
                        ?: "Worker request failed (HTTP ${response.code})."
                    val err = IOException(msg)
                    lastError = err
                    return Result.failure(err)
                }
            }
            Result.failure(lastError ?: IOException("Worker request failed."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun parseOverview(json: JSONObject, communityId: String): TestCommunityOverview {
        val summaryJson = json.optJSONObject("summary") ?: JSONObject()
        val summary = TestCommunitySummary(
            communityId = summaryJson.optString("communityId").ifBlank { communityId },
            status = TestCommunityAutomationStatus.fromRaw(summaryJson.optString("status")),
            targetAccountCount = summaryJson.optInt("targetAccountCount", 50),
            totalGeneratedAccounts = summaryJson.optInt("totalGeneratedAccounts", 0),
            activeAccountsCount = summaryJson.optInt("activeAccountsCount", 0),
            totalPostsCount = summaryJson.optInt("totalPostsCount", 0),
            totalStoriesCount = summaryJson.optInt("totalStoriesCount", 0),
            totalLikesCount = summaryJson.optInt("totalLikesCount", 0),
            totalCommentsCount = summaryJson.optInt("totalCommentsCount", 0),
            totalRepliesCount = summaryJson.optInt("totalRepliesCount", 0),
            totalFollowsCount = summaryJson.optInt("totalFollowsCount", 0),
            totalConversationsCount = summaryJson.optInt("totalConversationsCount", 0),
            totalMessagesCount = summaryJson.optInt("totalMessagesCount", 0),
            totalErrorsCount = summaryJson.optInt("totalErrorsCount", 0),
            lastActivityAtMs = summaryJson.optLong("lastActivityAtMs", 0L),
            lastRunId = summaryJson.optString("lastRunId")
        )

        val accountsArr = json.optJSONArray("accounts") ?: JSONArray()
        val accounts = buildList {
            for (i in 0 until accountsArr.length()) {
                val obj = accountsArr.optJSONObject(i) ?: continue
                add(
                    TestCommunityAccountSummary(
                        uid = obj.optString("uid"),
                        testCommunityId = obj.optString("testCommunityId").ifBlank { communityId },
                        seedIndex = obj.optInt("seedIndex", i + 1),
                        username = obj.optString("username"),
                        displayName = obj.optString("displayName"),
                        gender = obj.optString("gender", "Woman"),
                        age = obj.optInt("age", 25),
                        avatarUrl = obj.optString("avatarUrl"),
                        status = obj.optString("status", "ACTIVE"),
                        postsCount = obj.optInt("postsCount", 0),
                        storiesCount = obj.optInt("storiesCount", 0),
                        followsCount = obj.optInt("followsCount", 0),
                        likesCount = obj.optInt("likesCount", 0),
                        commentsCount = obj.optInt("commentsCount", 0),
                        messagesCount = obj.optInt("messagesCount", 0),
                        lastActiveAtMs = obj.optLong("lastActiveAtMs", 0L)
                    )
                )
            }
        }

        val logsArr = json.optJSONArray("recentLogs") ?: JSONArray()
        val logs = buildList {
            for (i in 0 until logsArr.length()) {
                val obj = logsArr.optJSONObject(i) ?: continue
                add(
                    TestActivityLogEntry(
                        id = obj.optString("id"),
                        actionType = obj.optString("actionType"),
                        actorUid = obj.optString("actorUid"),
                        actorName = obj.optString("actorName"),
                        summary = obj.optString("summary"),
                        status = obj.optString("status"),
                        errorMessage = obj.optString("errorMessage"),
                        createdAtMs = obj.optLong("createdAtMs", 0L)
                    )
                )
            }
        }

        val jobsArr = json.optJSONArray("recentDeletionJobs") ?: JSONArray()
        val jobs = buildList {
            for (i in 0 until jobsArr.length()) {
                val obj = jobsArr.optJSONObject(i) ?: continue
                add(parseDeletionJob(obj))
            }
        }

        return TestCommunityOverview(
            summary = summary,
            accounts = accounts,
            recentLogs = logs,
            recentDeletionJobs = jobs
        )
    }

    private fun parseDeletionJob(obj: JSONObject): TestDeletionJobSummary {
        val completedArr = obj.optJSONArray("completedUids") ?: JSONArray()
        val failedArr = obj.optJSONArray("failedUids") ?: JSONArray()
        val errArr = obj.optJSONArray("errors") ?: JSONArray()
        val errors = buildList {
            for (i in 0 until errArr.length()) {
                val msg = errArr.optString(i)
                if (msg.isNotBlank()) add(msg)
            }
        }
        return TestDeletionJobSummary(
            jobId = obj.optString("jobId").ifBlank { obj.optString("id") },
            scope = obj.optString("scope", "COMMUNITY"),
            status = obj.optString("status", "COMPLETED"),
            totalTargets = obj.optInt("totalTargets", 0),
            completedCount = completedArr.length(),
            failedCount = failedArr.length(),
            deletedDocsCount = obj.optInt("deletedDocsCount", 0),
            deletedMediaCount = obj.optInt("deletedMediaCount", 0),
            deletedAuthCount = obj.optInt("deletedAuthCount", 0),
            errors = errors,
            updatedAtMs = obj.optLong("updatedAtMs", 0L)
        )
    }

    private companion object {
        val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaTypeOrNull()
    }
}
