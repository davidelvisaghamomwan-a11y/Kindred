package com.example.data

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KindredMediaApiClientTest {

    private lateinit var server: LocalTestHttpServer

    @Before
    fun setUp() {
        server = LocalTestHttpServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.stop()
    }

    @Test
    fun configValidationAndCloudinaryVariantsWorkAndProtectPrivateUrls() {
        assertFalse(KindredMediaConfig.isConfiguredWorkerUrl(KindredMediaConfig.PLACEHOLDER_WORKER_BASE_URL))
        assertFalse(KindredMediaConfig.isConfiguredWorkerUrl(""))
        assertFalse(KindredMediaConfig.isConfiguredWorkerUrl("ftp://kindred-media-api.example.workers.dev"))
        assertTrue(KindredMediaConfig.isConfiguredWorkerUrl("https://kindred-media-api.acme.workers.dev"))
        assertTrue(KindredMediaConfig.isConfiguredWorkerUrl("http://127.0.0.1:8787"))

        val activeBaseUrl = KindredMediaConfig.defaultBaseUrl()
        assertTrue("Expected BuildConfig Worker base URL to be configured, got: $activeBaseUrl", KindredMediaConfig.isConfiguredWorkerUrl(activeBaseUrl))
        assertTrue(activeBaseUrl.startsWith("https://kindred-media-api."))
        assertTrue(activeBaseUrl.endsWith(".workers.dev"))
        assertEquals(
            "$activeBaseUrl/media/upload",
            KindredMediaConfig.buildEndpoint(activeBaseUrl, "/media/upload")
        )

        val rawCloudinary = "https://res.cloudinary.com/demo/image/upload/v1700000000/kindred/users/u1/avatar.jpg"
        val thumb = KindredMediaConfig.deriveCloudinaryImageVariant(rawCloudinary, maxWidth = 480)
        assertEquals(
            "https://res.cloudinary.com/demo/image/upload/f_auto,q_auto,c_limit,w_480/v1700000000/kindred/users/u1/avatar.jpg",
            thumb
        )

        val alreadyTransformed =
            "https://res.cloudinary.com/demo/image/upload/f_auto,q_auto:good,w_1440/v1700000000/kindred/avatar.jpg"
        assertEquals(
            "https://res.cloudinary.com/demo/image/upload/f_auto,q_auto,c_limit,w_320/v1700000000/kindred/avatar.jpg",
            KindredMediaConfig.deriveCloudinaryImageVariant(alreadyTransformed, maxWidth = 320)
        )

        val privateChatUrl = "https://kindred-media-api.acme.workers.dev/media/private/users/u1/chat_media/m1/pic.jpg"
        assertTrue(KindredMediaConfig.isPrivateMediaUrl(privateChatUrl))
        assertNull(KindredMediaConfig.deriveCloudinaryImageVariant(privateChatUrl, maxWidth = 480))
        assertEquals(privateChatUrl, KindredMediaConfig.optimizedImageModel(privateChatUrl, maxWidth = 480))
        assertEquals(
            "https://res.cloudinary.com/demo/image/upload/f_auto,q_auto,c_limit,w_360/v1700000000/kindred/users/u1/avatar.jpg",
            KindredMediaConfig.optimizedImageModel(rawCloudinary, maxWidth = 360)
        )
        assertTrue(KindredMediaConfig.isValidStoragePath("profile_pictures/u1/avatar.jpg"))
        assertTrue(KindredMediaConfig.isOwnedStoragePath("u1", "users/u1/chat_media/m1/a.jpg"))
        assertFalse(KindredMediaConfig.isOwnedStoragePath("u2", "users/u1/chat_media/m1/a.jpg"))
    }

    @Test
    fun uploadBytesMultipart_sendsBearerAuthAndReportsProgressAndCloudinaryUrls() = runTest {
        server.responder = { req ->
            val bodyStr = req.body.toString(StandardCharsets.UTF_8)
            assertEquals("POST", req.method)
            assertEquals("/media/upload", req.path)
            assertEquals("Bearer token-alpha", req.headers["authorization"])
            assertEquals("profile_pictures/u1/avatar.jpg", req.headers["x-object-key"])
            assertTrue(bodyStr.contains("name=\"objectKey\""))
            assertTrue(bodyStr.contains("profile_pictures/u1/avatar.jpg"))
            assertTrue(bodyStr.contains("name=\"contentType\""))
            assertTrue(bodyStr.contains("image/jpeg"))
            assertTrue(bodyStr.contains("name=\"file\""))

            TestHttpResponse(
                status = 200,
                body = """
                    {
                      "ok": true,
                      "objectKey": "profile_pictures/u1/avatar.jpg",
                      "storagePath": "profile_pictures/u1/avatar.jpg",
                      "bucketBinding": "KINDRED_PUBLIC",
                      "visibility": "public",
                      "mediaKind": "image",
                      "contentType": "image/jpeg",
                      "byteSize": 512,
                      "ownerUid": "u1",
                      "mediaUrl": "https://res.cloudinary.com/demo/image/upload/f_auto,q_auto/kindred/avatar.jpg",
                      "originalUrl": "${server.baseUrl}/media/public/profile_pictures/u1/avatar.jpg",
                      "thumbnailUrl": "https://res.cloudinary.com/demo/image/upload/f_auto,q_auto,w_480/kindred/avatar.jpg",
                      "cloudinaryPublicId": "kindred/avatar",
                      "cloudinaryOptimized": true
                    }
                """.trimIndent()
            )
        }

        val client = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "token-alpha" }
        )

        val progressEvents = CopyOnWriteArrayList<Float>()
        val payload = ByteArray(40 * 1024) { (it % 127).toByte() }
        val result = client.uploadBytesMultipart(
            bytes = payload,
            objectKey = "profile_pictures/u1/avatar.jpg",
            contentType = "image/jpeg",
            onProgress = { progressEvents.add(it) }
        )

        assertTrue("Expected upload success, got: $result", result.isSuccess)
        val upload = result.getOrThrow()
        assertEquals("KINDRED_PUBLIC", upload.bucketBinding)
        assertEquals("public", upload.visibility)
        assertTrue(upload.cloudinaryOptimized)
        assertEquals(
            "https://res.cloudinary.com/demo/image/upload/f_auto,q_auto/kindred/avatar.jpg",
            upload.mediaUrl
        )
        assertEquals(
            "https://res.cloudinary.com/demo/image/upload/f_auto,q_auto,w_480/kindred/avatar.jpg",
            upload.thumbnailUrl
        )
        assertTrue("Expected intermediate streaming progress events", progressEvents.size >= 3)
        assertEquals(1f, progressEvents.last(), 0.001f)
        for (i in 1 until progressEvents.size) {
            assertTrue("Progress must stay non-decreasing", progressEvents[i] >= progressEvents[i - 1])
        }
    }

    @Test
    fun uploadFileMultipart_supportsPrivateChatParticipantsAndVideoThumbnails() = runTest {
        val recordedHeaders = AtomicReference<Map<String, String>>(emptyMap())
        server.responder = { req ->
            recordedHeaders.set(req.headers)
            TestHttpResponse(
                status = 200,
                body = """
                    {
                      "ok": true,
                      "objectKey": "users/u1/chat_media/match_1/clip.mp4",
                      "storagePath": "users/u1/chat_media/match_1/clip.mp4",
                      "bucketBinding": "KINDRED_PRIVATE",
                      "visibility": "private",
                      "mediaKind": "video",
                      "contentType": "video/mp4",
                      "byteSize": 65536,
                      "ownerUid": "u1",
                      "mediaUrl": "${server.baseUrl}/media/private/users/u1/chat_media/match_1/clip.mp4?exp=999&sig=abc",
                      "originalUrl": "${server.baseUrl}/media/private/users/u1/chat_media/match_1/clip.mp4",
                      "thumbnailUrl": "",
                      "cloudinaryOptimized": false
                    }
                """.trimIndent()
            )
        }

        val tempVideo = File.createTempFile("kindred_chat_vid_", ".mp4").apply {
            writeBytes(ByteArray(64 * 1024) { 7 })
        }
        try {
            val client = KindredMediaApiClient(
                baseUrlProvider = { server.baseUrl },
                idTokenProvider = { "chat-token" }
            )
            val result = client.uploadFileMultipart(
                file = tempVideo,
                objectKey = "users/u1/chat_media/match_1/clip.mp4",
                contentType = "video/mp4",
                participantUids = listOf("u1", "u2", "u1")
            )

            assertTrue(result.isSuccess)
            val upload = result.getOrThrow()
            assertEquals("private", upload.visibility)
            assertFalse(upload.cloudinaryOptimized)
            assertTrue(KindredMediaConfig.isPrivateMediaUrl(upload.mediaUrl))
            assertNull(upload.thumbnailUrl)
            assertEquals("u1,u2", recordedHeaders.get()["x-match-participants"])
        } finally {
            tempVideo.delete()
        }
    }

    @Test
    fun uploadBytesMultipart_retriesOn503AndRefreshesTokenOnceOn401() = runTest {
        val attempts = AtomicInteger(0)
        val forceRefreshes = AtomicInteger(0)

        server.responder = { req ->
            when (attempts.incrementAndGet()) {
                1 -> TestHttpResponse(
                    status = 401,
                    body = """{"error":"TOKEN_EXPIRED","message":"Token expired"}"""
                )
                2 -> {
                    assertEquals("Bearer fresh-token", req.headers["authorization"])
                    TestHttpResponse(
                        status = 503,
                        body = """{"error":"TRANSIENT","message":"Edge busy"}"""
                    )
                }
                else -> {
                    assertEquals("Bearer fresh-token", req.headers["authorization"])
                    TestHttpResponse(
                        status = 200,
                        body = """
                            {
                              "ok": true,
                              "objectKey": "users/u1/stories/s1.jpg",
                              "storagePath": "users/u1/stories/s1.jpg",
                              "bucketBinding": "KINDRED_PUBLIC",
                              "visibility": "public",
                              "mediaKind": "image",
                              "contentType": "image/jpeg",
                              "byteSize": 64,
                              "ownerUid": "u1",
                              "mediaUrl": "https://res.cloudinary.com/demo/image/upload/v1/story.jpg",
                              "originalUrl": "${server.baseUrl}/media/public/users/u1/stories/s1.jpg",
                              "cloudinaryOptimized": true
                            }
                        """.trimIndent()
                    )
                }
            }
        }

        var currentToken = "stale-token"
        val client = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { forceRefresh ->
                if (forceRefresh) {
                    forceRefreshes.incrementAndGet()
                    currentToken = "fresh-token"
                }
                currentToken
            }
        )

        val res = client.uploadBytesMultipart(
            bytes = byteArrayOf(1, 2, 3, 4),
            objectKey = "users/u1/stories/s1.jpg",
            contentType = "image/jpeg"
        )

        assertTrue("Expected retry + refresh recovery, got: $res", res.isSuccess)
        assertEquals(3, attempts.get())
        assertEquals(1, forceRefreshes.get())
    }

    @Test
    fun uploadBytesMultipart_doesNotRetryNonRetryable403() = runTest {
        val attempts = AtomicInteger(0)
        server.responder = {
            attempts.incrementAndGet()
            TestHttpResponse(
                status = 403,
                body = """{"error":"FORBIDDEN_KEY_PREFIX","message":"You can only write under your UID prefix."}"""
            )
        }

        val client = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "valid-token" }
        )

        val res = client.uploadBytesMultipart(
            bytes = byteArrayOf(1, 2, 3),
            objectKey = "users/other_uid/stories/s1.jpg",
            contentType = "image/jpeg"
        )

        assertTrue(res.isFailure)
        assertEquals(1, attempts.get())
        val ex = res.exceptionOrNull() as? WorkerMediaException
        assertNotNull(ex)
        assertEquals(403, ex!!.httpStatus)
        assertEquals("FORBIDDEN_KEY_PREFIX", ex.errorCode)
        assertFalse(ex.isRetryable)
    }

    @Test
    fun uploadBytesMultipart_cancellingCoroutineCancelsInFlightHttpCall() = runBlocking {
        val requestArrived = CountDownLatch(1)
        val releaseServer = CountDownLatch(1)
        server.responder = {
            requestArrived.countDown()
            releaseServer.await(5, TimeUnit.SECONDS)
            TestHttpResponse(status = 200, body = "{}")
        }

        val client = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "token-cancel" }
        )

        var caughtCancel = false
        val job = launch(Dispatchers.IO) {
            try {
                client.uploadBytesMultipart(
                    bytes = byteArrayOf(9, 8, 7),
                    objectKey = "users/u1/reels/r1.mp4",
                    contentType = "video/mp4"
                )
            } catch (_: CancellationException) {
                caughtCancel = true
            }
        }

        assertTrue("Server did not receive upload request in time", requestArrived.await(3, TimeUnit.SECONDS))
        job.cancel()
        job.join()
        releaseServer.countDown()
        delay(20L)
        assertTrue("Expected CancellationException when upload job is cancelled", caughtCancel)
    }

    @Test
    fun privateMediaAuthInterceptor_attachesTokenOnlyToConfiguredPrivateRoutes() {
        val requests = CopyOnWriteArrayList<TestHttpRequest>()
        server.responder = { req ->
            requests.add(req)
            TestHttpResponse(status = 200, body = "ok-bytes")
        }

        val apiClient = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "secret-firebase-jwt" },
            httpClient = OkHttpClient.Builder().build()
        )
        val imageClient = apiClient.buildAuthenticatedImageClient()

        imageClient.newCall(
            Request.Builder().url("${server.baseUrl}/media/private/users/u1/chat_media/m1/photo.jpg").get().build()
        ).execute().close()

        imageClient.newCall(
            Request.Builder().url("${server.baseUrl}/media/public/profile_pictures/u1/avatar.jpg").get().build()
        ).execute().close()

        assertEquals(2, requests.size)
        assertEquals("Bearer secret-firebase-jwt", requests[0].headers["authorization"])
        assertNull("Public URL must never receive Bearer token", requests[1].headers["authorization"])

        assertFalse(
            KindredMediaApiClient.shouldAttachBearerAuth(
                url = "https://res.cloudinary.com/demo/image/upload/media/private/fake.jpg",
                configuredBaseUrl = server.baseUrl
            )
        )
    }

    @Test
    fun signUrlDeleteAndCloudMediaStorageServiceDelegationWorkEndToEnd() = runTest {
        server.responder = { req ->
            when {
                req.method == "POST" && req.path == "/media/upload" -> TestHttpResponse(
                    status = 200,
                    body = """
                        {
                          "ok": true,
                          "objectKey": "users/u1/reels/vid_1.mp4",
                          "storagePath": "users/u1/reels/vid_1.mp4",
                          "bucketBinding": "KINDRED_PUBLIC",
                          "visibility": "public",
                          "mediaKind": "video",
                          "contentType": "video/mp4",
                          "byteSize": 100,
                          "ownerUid": "u1",
                          "mediaUrl": "https://res.cloudinary.com/demo/video/upload/q_auto/vid_1.mp4",
                          "originalUrl": "${server.baseUrl}/media/public/users/u1/reels/vid_1.mp4",
                          "thumbnailUrl": "https://res.cloudinary.com/demo/video/upload/so_0,f_jpg/vid_1.jpg",
                          "cloudinaryOptimized": true
                        }
                    """.trimIndent()
                )
                req.method == "POST" && req.path == "/media/sign-url" -> TestHttpResponse(
                    status = 200,
                    body = """{"ok":true,"url":"${server.baseUrl}/media/private/users/u1/chat_media/m1/pic.jpg?exp=999&sig=sig"}"""
                )
                req.method == "DELETE" && req.path == "/media/object" -> {
                    assertTrue(req.query.contains("key=users%2Fu1%2Freels%2Fvid_1.mp4"))
                    TestHttpResponse(status = 200, body = """{"ok":true,"deleted":true}""")
                }
                else -> TestHttpResponse(status = 404, body = """{"error":"NOT_FOUND"}""")
            }
        }

        val apiClient = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "uid-u1-token" }
        )

        val storageService = CloudMediaStorageService(
            currentUidProvider = { "u1" },
            workerApiClient = apiClient
        )

        val uploadRes = storageService.uploadBytesWithMeta(
            bytes = ByteArray(128) { 5 },
            remotePath = "users/u1/reels/vid_1.mp4",
            contentType = "video/mp4"
        )
        assertTrue(uploadRes.isSuccess)
        val meta = uploadRes.getOrThrow()
        assertEquals("https://res.cloudinary.com/demo/video/upload/q_auto/vid_1.mp4", meta.downloadUrl)
        assertEquals("https://res.cloudinary.com/demo/video/upload/so_0,f_jpg/vid_1.jpg", meta.thumbnailUrl)
        assertTrue(meta.cloudinaryOptimized)

        val signed = storageService.refreshSignedPrivateUrl("users/u1/chat_media/m1/pic.jpg")
        assertTrue(signed.isSuccess)
        assertTrue(signed.getOrThrow().contains("sig=sig"))

        assertFalse(
            "Service must refuse deleting another user's object",
            storageService.deleteFileIfOwned("users/other_uid/reels/vid_1.mp4")
        )
        assertTrue(storageService.deleteFileIfOwned("users/u1/reels/vid_1.mp4"))
    }

    @Test
    fun clientValidation_rejectsOversizedDisallowedMimeAndInvalidPathsBeforeNetwork() = runTest {
        val networkCalls = AtomicInteger(0)
        server.responder = {
            networkCalls.incrementAndGet()
            TestHttpResponse(status = 200, body = "{}")
        }

        val client = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "token" }
        )

        val tooLargeImageErr = KindredMediaApiClient.validateUploadRequest(
            rawObjectKey = "users/u1/feed_posts/big.jpg",
            rawContentType = "image/jpeg",
            byteSize = KindredMediaApiClient.MAX_IMAGE_BYTES + 1L
        )
        assertNotNull(tooLargeImageErr)
        assertEquals(413, tooLargeImageErr!!.httpStatus)

        val tooLargeAudioErr = KindredMediaApiClient.validateUploadRequest(
            rawObjectKey = "users/u1/chat_media/m1/voice.m4a",
            rawContentType = "audio/mp4; codecs=\"mp4a.40.2\"",
            byteSize = KindredMediaApiClient.MAX_AUDIO_BYTES + 1L
        )
        assertNotNull(tooLargeAudioErr)
        assertEquals(413, tooLargeAudioErr!!.httpStatus)

        val tooLargeVideoErr = KindredMediaApiClient.validateUploadRequest(
            rawObjectKey = "users/u1/reels/huge.mp4",
            rawContentType = "video/mp4",
            byteSize = KindredMediaApiClient.MAX_VIDEO_BYTES + 1L
        )
        assertNotNull(tooLargeVideoErr)
        assertEquals(413, tooLargeVideoErr!!.httpStatus)

        val badVerificationType = client.uploadBytesMultipart(
            bytes = byteArrayOf(1, 2, 3),
            objectKey = "users/u1/verification/selfie.mp4",
            contentType = "video/mp4"
        )
        assertTrue(badVerificationType.isFailure)
        assertEquals(415, (badVerificationType.exceptionOrNull() as WorkerMediaException).httpStatus)

        val badReelsAudio = client.uploadBytesMultipart(
            bytes = byteArrayOf(1, 2, 3),
            objectKey = "users/u1/reels/audio.m4a",
            contentType = "audio/mp4"
        )
        assertTrue(badReelsAudio.isFailure)
        assertEquals(415, (badReelsAudio.exceptionOrNull() as WorkerMediaException).httpStatus)

        val badTraversalKey = client.uploadBytesMultipart(
            bytes = byteArrayOf(1, 2, 3),
            objectKey = "users/u1/chat_media/../secret.jpg",
            contentType = "image/jpeg"
        )
        assertTrue(badTraversalKey.isFailure)
        assertEquals(400, (badTraversalKey.exceptionOrNull() as WorkerMediaException).httpStatus)

        assertEquals("Pre-flight validation must abort before opening HTTP calls", 0, networkCalls.get())
        assertEquals("image/jpeg", KindredMediaApiClient.normalizeMimeType("image/jpg"))
        assertEquals("audio/mp4", KindredMediaApiClient.normalizeMimeType("audio/mp4; codecs=\"mp4a.40.2\""))
    }

    @Test
    fun privateMediaAuthInterceptor_refreshesTokenOnceOn401() {
        val authHeadersSeen = CopyOnWriteArrayList<String?>()
        val forceRefreshes = AtomicInteger(0)
        server.responder = { req ->
            val auth = req.headers["authorization"]
            authHeadersSeen.add(auth)
            if (auth == "Bearer fresh-coil-token") {
                TestHttpResponse(status = 200, body = "image-bytes")
            } else {
                TestHttpResponse(status = 401, body = """{"error":"TOKEN_EXPIRED"}""")
            }
        }

        var token = "stale-coil-token"
        val apiClient = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { force ->
                if (force) {
                    forceRefreshes.incrementAndGet()
                    token = "fresh-coil-token"
                }
                token
            },
            httpClient = OkHttpClient.Builder().build()
        )
        val imageClient = apiClient.buildAuthenticatedImageClient()

        imageClient.newCall(
            Request.Builder().url("${server.baseUrl}/media/private/users/u1/verification/selfie.jpg").get().build()
        ).execute().use { resp ->
            assertEquals(200, resp.code)
        }

        assertEquals(1, forceRefreshes.get())
        assertEquals(listOf("Bearer stale-coil-token", "Bearer fresh-coil-token"), authHeadersSeen.toList())
    }

    @Test
    fun downloadAuthorized_refreshesTokenForPrivateAndRetriesPublicWithoutBearer() = runTest {
        val seenPrivateAuth = CopyOnWriteArrayList<String?>()
        val seenPublicAuth = CopyOnWriteArrayList<String?>()
        server.responder = { req ->
            when {
                req.path.startsWith("/media/private/") -> {
                    val auth = req.headers["authorization"]
                    seenPrivateAuth.add(auth)
                    if (auth == "Bearer refreshed-dl-token") {
                        TestHttpResponse(status = 200, body = "private-payload")
                    } else {
                        TestHttpResponse(status = 401, body = """{"error":"TOKEN_EXPIRED"}""")
                    }
                }
                req.path.startsWith("/media/public/") -> {
                    seenPublicAuth.add(req.headers["authorization"])
                    if (seenPublicAuth.size == 1) {
                        TestHttpResponse(status = 503, body = """{"error":"TEMP_UNAVAILABLE"}""")
                    } else {
                        TestHttpResponse(status = 200, body = "public-payload")
                    }
                }
                else -> TestHttpResponse(status = 404, body = "not found")
            }
        }

        var token = "expired-dl-token"
        val client = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { force ->
                if (force) token = "refreshed-dl-token"
                token
            }
        )

        val privBytes = client.downloadBytesAuthorized("${server.baseUrl}/media/private/users/u1/chat_media/m1/pic.jpg")
        assertTrue("Expected private download to recover via forced refresh: $privBytes", privBytes.isSuccess)
        assertEquals("private-payload", privBytes.getOrThrow().toString(StandardCharsets.UTF_8))
        assertEquals(listOf("Bearer expired-dl-token", "Bearer refreshed-dl-token"), seenPrivateAuth.toList())

        val outFile = File.createTempFile("kindred_dl_test_", ".txt")
        try {
            val pubFileRes = client.downloadToFileAuthorized(
                "${server.baseUrl}/media/public/users/u1/feed_posts/p1.jpg",
                outFile
            )
            assertTrue("Expected public download retry recovery: $pubFileRes", pubFileRes.isSuccess)
            assertEquals("public-payload", outFile.readText())
            assertEquals(listOf<String?>(null, null), seenPublicAuth.toList())
        } finally {
            outFile.delete()
        }
    }

    @Test
    fun deleteFileIfOwned_returnsFalseOnWorkerFailureWithoutFallingBackToFirebaseStorage() = runTest {
        server.responder = {
            TestHttpResponse(status = 403, body = """{"error":"FORBIDDEN","message":"Not allowed"}""")
        }
        val apiClient = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "valid-token" }
        )
        val storageService = CloudMediaStorageService(
            authProvider = { throw AssertionError("Should not fall back to FirebaseStorage when Worker is configured") },
            storageProvider = { throw AssertionError("Should not access FirebaseStorage when Worker is configured") },
            currentUidProvider = { "u1" },
            workerApiClient = apiClient
        )

        val deleted = storageService.deleteFileIfOwned("users/u1/feed_posts/p1.jpg")
        assertFalse(deleted)
    }

    @Test
    fun uploadBytesWithMeta_uploadsProfilePictureViaWorkerAndNeverTouchesFirebaseStorage() = runTest {
        val seenAuthHeaders = CopyOnWriteArrayList<String>()
        val seenObjectKeyHeaders = CopyOnWriteArrayList<String>()
        var attempts = 0
        server.responder = { req ->
            attempts++
            seenAuthHeaders += req.headers["authorization"].orEmpty()
            seenObjectKeyHeaders += req.headers["x-object-key"].orEmpty()
            if (attempts == 1) {
                TestHttpResponse(status = 401, body = """{"error":"UNAUTHORIZED","message":"Expired token"}""")
            } else {
                TestHttpResponse(
                    status = 200,
                    body = """
                        {
                          "ok": true,
                          "objectKey": "profile_pictures/u1/profile_1.jpg",
                          "storagePath": "profile_pictures/u1/profile_1.jpg",
                          "bucketBinding": "KINDRED_PUBLIC",
                          "visibility": "public",
                          "mediaKind": "image",
                          "contentType": "image/jpeg",
                          "byteSize": 8,
                          "ownerUid": "u1",
                          "mediaUrl": "https://res.cloudinary.com/demo/image/upload/v1/kindred/profile_pictures/u1/profile_1.jpg",
                          "originalUrl": "${server.baseUrl}/media/public/profile_pictures/u1/profile_1.jpg",
                          "cloudinaryOptimized": true
                        }
                    """.trimIndent()
                )
            }
        }

        var token = "stale-token"
        val apiClient = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { force ->
                if (force) token = "fresh-token"
                token
            }
        )
        val storageService = CloudMediaStorageService(
            authProvider = { throw AssertionError("Should not invoke FirebaseStorage when Worker is configured") },
            storageProvider = { throw AssertionError("Should not access FirebaseStorage when Worker is configured") },
            currentUidProvider = { "u1" },
            workerApiClient = apiClient
        )

        val result = storageService.uploadBytesWithMeta(
            bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4),
            remotePath = "profile_pictures/u1/profile_1.jpg",
            contentType = "image/jpeg"
        )

        assertTrue("Expected Worker R2 upload to succeed after 401 refresh: $result", result.isSuccess)
        val meta = result.getOrThrow()
        assertEquals(
            "https://res.cloudinary.com/demo/image/upload/v1/kindred/profile_pictures/u1/profile_1.jpg",
            meta.downloadUrl
        )
        assertEquals("profile_pictures/u1/profile_1.jpg", meta.storagePath)
        assertEquals("KINDRED_PUBLIC", meta.bucketName)
        assertEquals(listOf("Bearer stale-token", "Bearer fresh-token"), seenAuthHeaders.toList())
        assertEquals(listOf("profile_pictures/u1/profile_1.jpg", "profile_pictures/u1/profile_1.jpg"), seenObjectKeyHeaders.toList())
    }

    @Test
    fun uploadBytesWithMeta_failsLoudlyOnWorkerErrorWithoutSilentFallbackOrInlineClassification() = runTest {
        server.responder = {
            TestHttpResponse(status = 500, body = """{"error":"R2_UPLOAD_FAILED","message":"R2 put failed"}""")
        }
        val apiClient = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "valid-token" }
        )
        val storageService = CloudMediaStorageService(
            authProvider = { throw AssertionError("Should not fall back to FirebaseStorage on Worker error") },
            storageProvider = { throw AssertionError("Should not fall back to FirebaseStorage on Worker error") },
            currentUidProvider = { "u1" },
            workerApiClient = apiClient
        )

        val result = storageService.uploadBytesWithMeta(
            bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4),
            remotePath = "profile_pictures/u1/profile_fail.jpg",
            contentType = "image/jpeg"
        )

        assertTrue(result.isFailure)
        val err = result.exceptionOrNull()
        assertTrue(err is WorkerMediaException)
        assertFalse(
            "Worker error must NOT be treated as storage-unavailable inline Firestore fallback",
            CloudMediaStorageService.isStorageUnavailableError(err!!)
        )
    }

    @Test
    fun uploadBytesWithMeta_failsLoudlyWhenWorkerUnconfiguredAndFirebaseFallbackDisabled() = runTest {
        val apiClient = KindredMediaApiClient(
            baseUrlProvider = { "" },
            idTokenProvider = { "valid-token" }
        )
        val storageService = CloudMediaStorageService(
            authProvider = { throw AssertionError("FirebaseStorage fallback must be disabled by default") },
            storageProvider = { throw AssertionError("FirebaseStorage fallback must be disabled by default") },
            currentUidProvider = { "u1" },
            workerApiClient = apiClient
        )

        val result = storageService.uploadBytesWithMeta(
            bytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 1, 2, 3, 4),
            remotePath = "profile_pictures/u1/profile_unconf.jpg",
            contentType = "image/jpeg"
        )

        assertTrue(result.isFailure)
        val err = result.exceptionOrNull() as? WorkerMediaException
        assertNotNull(err)
        assertEquals("WORKER_URL_NOT_CONFIGURED", err?.errorCode)
        assertFalse(CloudMediaStorageService.isStorageUnavailableError(err!!))
    }

    private data class TestHttpRequest(
        val method: String,
        val path: String,
        val query: String,
        val headers: Map<String, String>,
        val body: ByteArray
    )

    private data class TestHttpResponse(
        val status: Int,
        val body: String
    )

    private class LocalTestHttpServer {
        private var socket: ServerSocket? = null
        @Volatile
        private var running = false
        var responder: (TestHttpRequest) -> TestHttpResponse = { TestHttpResponse(200, "{}") }

        val baseUrl: String
            get() = "http://127.0.0.1:${socket!!.localPort}"

        fun start() {
            val serverSocket = ServerSocket(0)
            socket = serverSocket
            running = true
            thread(isDaemon = true, name = "KindredTestHttpServer") {
                while (running && !serverSocket.isClosed) {
                    val client = runCatching { serverSocket.accept() }.getOrNull() ?: break
                    thread(isDaemon = true) { handleClient(client) }
                }
            }
        }

        fun stop() {
            running = false
            runCatching { socket?.close() }
        }

        private fun handleClient(client: Socket) {
            client.use { sock ->
                val input = BufferedInputStream(sock.getInputStream())
                val requestLine = readLine(input) ?: return
                val parts = requestLine.split(" ")
                if (parts.size < 2) return
                val method = parts[0].uppercase()
                val fullTarget = parts[1]
                val path = fullTarget.substringBefore("?")
                val query = fullTarget.substringAfter("?", "")

                val headers = LinkedHashMap<String, String>()
                while (true) {
                    val line = readLine(input) ?: break
                    if (line.isEmpty()) break
                    val idx = line.indexOf(':')
                    if (idx > 0) {
                        headers[line.substring(0, idx).trim().lowercase()] =
                            line.substring(idx + 1).trim()
                    }
                }

                val bodyBytes = when {
                    headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true ->
                        readChunkedBody(input)
                    else -> {
                        val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                        readFixedBytes(input, contentLength)
                    }
                }

                val resp = runCatching {
                    responder(TestHttpRequest(method, path, query, headers, bodyBytes))
                }.getOrElse { err ->
                    TestHttpResponse(500, """{"error":"TEST_SERVER_ERROR","message":"${err.message}"}""")
                }

                val payload = resp.body.toByteArray(StandardCharsets.UTF_8)
                val reason = when (resp.status) {
                    200 -> "OK"
                    401 -> "Unauthorized"
                    403 -> "Forbidden"
                    404 -> "Not Found"
                    503 -> "Service Unavailable"
                    else -> "Error"
                }
                val headerBytes = (
                    "HTTP/1.1 ${resp.status} $reason\r\n" +
                        "Content-Type: application/json; charset=utf-8\r\n" +
                        "Content-Length: ${payload.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray(StandardCharsets.US_ASCII)
                val out = sock.getOutputStream()
                out.write(headerBytes)
                out.write(payload)
                out.flush()
            }
        }

        private fun readLine(input: InputStream): String? {
            val buf = ByteArrayOutputStream()
            var prev = -1
            while (true) {
                val b = input.read()
                if (b == -1) return if (buf.size() == 0) null else buf.toString(StandardCharsets.US_ASCII.name())
                if (b == '\n'.code) {
                    val bytes = buf.toByteArray()
                    val end = if (prev == '\r'.code && bytes.isNotEmpty()) bytes.size - 1 else bytes.size
                    return String(bytes, 0, end, StandardCharsets.US_ASCII)
                }
                buf.write(b)
                prev = b
            }
        }

        private fun readFixedBytes(input: InputStream, length: Int): ByteArray {
            if (length <= 0) return ByteArray(0)
            val result = ByteArray(length)
            var offset = 0
            while (offset < length) {
                val read = input.read(result, offset, length - offset)
                if (read <= 0) break
                offset += read
            }
            return if (offset == length) result else result.copyOf(offset)
        }

        private fun readChunkedBody(input: InputStream): ByteArray {
            val out = ByteArrayOutputStream()
            while (true) {
                val sizeLine = readLine(input) ?: break
                val size = sizeLine.substringBefore(";").trim().toIntOrNull(16) ?: break
                if (size == 0) {
                    readLine(input)
                    break
                }
                out.write(readFixedBytes(input, size))
                readLine(input)
            }
            return out.toByteArray()
        }
    }

    @Test
    fun fetchD1PostsUsesFirebaseBearerAuthAndEncodesStableCursor() = runTest {
        server.responder = { req ->
            assertEquals("GET", req.method)
            assertEquals("/v1/posts", req.path)
            assertTrue(req.query.startsWith("limit=25&before="))
            assertTrue(req.query.contains("%7Cpost-1"))
            assertEquals("Bearer d1-token", req.headers["authorization"])
            TestHttpResponse(status = 200, body = """{"ok":true,"posts":[],"nextCursor":null}""")
        }
        val client = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "d1-token" }
        )
        val result = client.fetchD1Posts(limit = 25, before = "2026-12-06T00:00:00.000Z|post-1")
        assertTrue("Expected D1 feed success, got: $result", result.isSuccess)
        assertTrue(result.getOrThrow().optBoolean("ok"))
    }

    @Test
    fun createD1PostUsesAuthenticatedPostAndDoesNotTrustClientIdentity() = runTest {
        server.responder = { req ->
            assertEquals("POST", req.method)
            assertEquals("/v1/posts", req.path)
            assertEquals("Bearer d1-token", req.headers["authorization"])
            val body = org.json.JSONObject(req.body.toString(StandardCharsets.UTF_8))
            assertEquals("users/u1/feed_posts/p1.jpg", body.getString("mediaStoragePath"))
            TestHttpResponse(status = 201, body = """{"ok":true,"id":"post-1"}""")
        }
        val client = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "d1-token" }
        )
        val result = client.createD1Post(
            org.json.JSONObject()
                .put("caption", "Hello Kindred")
                .put("mediaType", "PHOTO")
                .put("mediaStoragePath", "users/u1/feed_posts/p1.jpg")
                .put("userId", "forged-user")
                .put("authorId", "forged-user")
        )
        assertTrue("Expected D1 post creation success, got: $result", result.isSuccess)
        assertEquals("post-1", result.getOrThrow().getString("id"))
    }

    @Test
    fun d1PostLikeCommentAndDeleteUseAuthenticatedRoutes() = runTest {
        val expected = listOf(
            "PUT" to "/v1/posts/post-1/like",
            "PUT" to "/v1/posts/post-1/save",
            "POST" to "/v1/posts/post-1/comments",
            "PUT" to "/v1/posts/post-1/comments/comment-1/like",
            "DELETE" to "/v1/posts/post-1/comments/comment-1",
            "DELETE" to "/v1/posts/post-1"
        )
        val index = AtomicInteger(0)
        server.responder = { req ->
            val route = expected[index.getAndIncrement()]
            assertEquals(route.first, req.method)
            assertEquals(route.second, req.path)
            assertEquals("Bearer d1-token", req.headers["authorization"])
            TestHttpResponse(status = 200, body = """{"ok":true}""")
        }
        val client = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "d1-token" }
        )
        assertTrue(client.setD1PostLike("post-1", true).isSuccess)
        assertTrue(client.setD1PostSave("post-1", true).isSuccess)
        assertTrue(client.addD1PostComment("post-1", "Nice photo").isSuccess)
        assertTrue(client.setD1CommentLike("post-1", "comment-1", true).isSuccess)
        assertTrue(client.deleteD1Comment("post-1", "comment-1").isSuccess)
        assertTrue(client.deleteD1Post("post-1").isSuccess)
        assertEquals(6, index.get())
    }


    @Test
    fun d1ReelClientUsesAuthenticatedRoutes() = runTest {
        val expected = listOf(
            Triple("GET", "/v1/reels", "limit=12"),
            Triple("POST", "/v1/reels", "")
        )
        val index = AtomicInteger(0)
        server.responder = { req ->
            val route = expected[index.getAndIncrement()]
            assertEquals(route.first, req.method)
            assertEquals(route.second, req.path)
            assertEquals(route.third, req.query)
            assertEquals("Bearer reel-token", req.headers["authorization"])
            TestHttpResponse(status = if (req.method == "POST") 201 else 200, body = """{"ok":true,"reels":[]}""")
        }
        val client = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "reel-token" }
        )
        assertTrue(client.fetchD1Reels(limit = 12).isSuccess)
        assertTrue(
            client.createD1Reel(
                org.json.JSONObject()
                    .put("mediaType", "VIDEO")
                    .put("mediaStoragePath", "users/u1/reels/r1.mp4")
            ).isSuccess
        )
        assertEquals(2, index.get())
    }


    @Test
    fun d1ProfileGridAndSinglePostReadsUseEncodedAuthorAndPostIds() = runTest {
        val expected = listOf(
            Triple("GET", "/v1/posts", "limit=20&authorUid=user%2Fone"),
            Triple("GET", "/v1/reels/reel%2Fone", "")
        )
        val index = AtomicInteger(0)
        server.responder = { req ->
            val route = expected[index.getAndIncrement()]
            assertEquals(route.first, req.method)
            assertEquals(route.second, req.path)
            assertEquals(route.third, req.query)
            assertEquals("Bearer profile-grid-token", req.headers["authorization"])
            TestHttpResponse(status = 200, body = """{"ok":true}""")
        }
        val client = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "profile-grid-token" }
        )
        assertTrue(client.fetchD1Posts(authorUid = "user/one").isSuccess)
        assertTrue(client.fetchD1Reel("reel/one").isSuccess)
        assertEquals(2, index.get())
    }


    @Test
    fun d1StoryClientUsesAuthenticatedLifecycleRoutes() = runTest {
        val expected = listOf(
            Triple("GET", "/v1/stories", "authorUid=user%2Fone"),
            Triple("POST", "/v1/stories", ""),
            Triple("POST", "/v1/stories/story-1/view", ""),
            Triple("PUT", "/v1/stories/story-1/like", ""),
            Triple("DELETE", "/v1/stories/story-1", "")
        )
        val index = AtomicInteger(0)
        server.responder = { req ->
            val route = expected[index.getAndIncrement()]
            assertEquals(route.first, req.method)
            assertEquals(route.second, req.path)
            assertEquals(route.third, req.query)
            assertEquals("Bearer story-token", req.headers["authorization"])
            TestHttpResponse(status = if (req.method == "POST" && req.path == "/v1/stories") 201 else 200, body = """{"ok":true}""")
        }
        val client = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "story-token" }
        )
        assertTrue(client.fetchD1Stories(authorUid = "user/one").isSuccess)
        assertTrue(client.createD1Story(org.json.JSONObject().put("mediaType", "PHOTO")).isSuccess)
        assertTrue(client.markD1StoryViewed("story-1").isSuccess)
        assertTrue(client.setD1StoryLike("story-1", true).isSuccess)
        assertTrue(client.deleteD1Story("story-1").isSuccess)
        assertEquals(5, index.get())
    }


    @Test
    fun d1HighlightClientUsesAuthenticatedOwnerAndAdminRoutes() = runTest {
        val expected = listOf(
            Triple("GET", "/v1/highlights", "authorUid=user%2Fone"),
            Triple("POST", "/v1/highlights", ""),
            Triple("PUT", "/v1/highlights/highlight-1", ""),
            Triple("DELETE", "/v1/highlights/highlight-1", "")
        )
        val index = AtomicInteger(0)
        server.responder = { req ->
            val route = expected[index.getAndIncrement()]
            assertEquals(route.first, req.method)
            assertEquals(route.second, req.path)
            assertEquals(route.third, req.query)
            assertEquals("Bearer highlight-token", req.headers["authorization"])
            TestHttpResponse(status = if (req.method == "POST") 201 else 200, body = """{"ok":true}""")
        }
        val client = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "highlight-token" }
        )
        assertTrue(client.fetchD1Highlights(authorUid = "user/one").isSuccess)
        assertTrue(client.createD1Highlight(org.json.JSONObject().put("title", "Trips")).isSuccess)
        assertTrue(client.updateD1Highlight("highlight-1", org.json.JSONObject().put("title", "Travel")).isSuccess)
        assertTrue(client.deleteD1Highlight("highlight-1").isSuccess)
        assertEquals(4, index.get())
    }

}
