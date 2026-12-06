package com.example.data

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class FeedAndDiscoveryDataSourceTest {


    @Test
    fun d1FeedOffloadIsEnabledOnlyForDebugBuildsWithWorkerUrl() {
        assertTrue(shouldUseD1FeedOffload(debugBuild = true, workerUrlConfigured = true))
        assertFalse(shouldUseD1FeedOffload(debugBuild = false, workerUrlConfigured = true))
        assertFalse(shouldUseD1FeedOffload(debugBuild = true, workerUrlConfigured = false))
        assertFalse(shouldUseD1FeedOffload(debugBuild = false, workerUrlConfigured = false))
    }

    @Test
    fun parseD1FeedPostsPayloadMapsR2MediaAndViewerEngagement() {
        val payload = JSONObject(
            """
            {
              "ok": true,
              "posts": [{
                "id": "post-1",
                "userId": "author-1",
                "authorId": "author-1",
                "authorName": "Kindred Member",
                "caption": "Hello",
                "mediaType": "PHOTO",
                "mediaStoragePath": "users/author-1/feed_posts/photo.jpg",
                "mediaStoragePaths": ["users/author-1/feed_posts/photo.jpg"],
                "thumbnailStoragePath": "users/author-1/feed_posts/thumb.jpg",
                "likedByMe": true,
                "savedByMe": true,
                "likesCount": 4,
                "commentCount": 2,
                "isTestAccount": true,
                "testCommunityId": "community-1",
                "createdAt": "2026-12-06T07:00:00.000Z"
              }]
            }
            """.trimIndent()
        )

        val posts = parseD1FeedPostsPayload(
            payload,
            viewerUid = "viewer-1",
            workerBaseUrl = "https://kindred-media-api.test.workers.dev"
        )

        assertEquals(1, posts.size)
        val post = posts.single()
        assertEquals("post-1", post.id)
        assertEquals("author-1", post.userId)
        assertEquals("users/author-1/feed_posts/photo.jpg", post.mediaStoragePath)
        assertEquals(
            "https://kindred-media-api.test.workers.dev/media/public/users/author-1/feed_posts/photo.jpg",
            post.mediaUrl
        )
        assertEquals(
            "https://kindred-media-api.test.workers.dev/media/public/users/author-1/feed_posts/thumb.jpg",
            post.thumbnailDataUrl
        )
        assertEquals(listOf("viewer-1"), post.likedByUids)
        assertEquals(listOf("viewer-1"), post.savedByUids)
        assertEquals(4L, post.likesCount)
        assertEquals(2L, post.commentCount)
        assertTrue(post.isTestAccount)
        assertEquals("community-1", post.testCommunityId)
        assertTrue(post.createdAt != null)
    }

    @Test
    fun parseD1ReelsPayloadMapsR2VideoAndThumbnailUrls() {
        val payload = JSONObject(
            """
            {
              "ok": true,
              "reels": [{
                "id": "reel-1",
                "userId": "author-1",
                "authorName": "Kindred Member",
                "caption": "A short video",
                "mediaType": "VIDEO",
                "mediaStoragePath": "users/author-1/reels/clip.mp4",
                "thumbnailStoragePath": "users/author-1/reels/clip_thumb.jpg",
                "likedByMe": false,
                "savedByMe": true,
                "likesCount": 7,
                "commentCount": 3
              }]
            }
            """.trimIndent()
        )

        val reels = parseD1ReelsPayload(
            payload,
            viewerUid = "viewer-1",
            workerBaseUrl = "https://kindred-media-api.test.workers.dev"
        )

        assertEquals(1, reels.size)
        val reel = reels.single()
        assertEquals("reel-1", reel.id)
        assertEquals("users/author-1/reels/clip.mp4", reel.mediaStoragePath)
        assertEquals(
            "https://kindred-media-api.test.workers.dev/media/public/users/author-1/reels/clip.mp4",
            reel.mediaDataUrl
        )
        assertEquals(
            "https://kindred-media-api.test.workers.dev/media/public/users/author-1/reels/clip_thumb.jpg",
            reel.thumbnailDataUrl
        )
        assertTrue(reel.likedByUids.isEmpty())
        assertEquals(listOf("viewer-1"), reel.savedByUids)
    }
}
