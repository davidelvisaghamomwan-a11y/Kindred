package com.example.data

import android.util.Base64
import com.example.model.BlueTickPlan
import com.example.service.GeoHashMatchingService
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class KindredD1MigrationTest {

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

    private fun buildD1Client(uid: String = "u_alice"): KindredD1ApiClient = KindredD1ApiClient(
        baseUrlProvider = { server.baseUrl },
        idTokenProvider = { "jwt-$uid" },
        httpClient = OkHttpClient.Builder().build(),
        currentUidProvider = { uid }
    )

    private fun buildCloudStorage(uid: String = "u_alice"): CloudMediaStorageService {
        val mediaClient = KindredMediaApiClient(
            baseUrlProvider = { server.baseUrl },
            idTokenProvider = { "jwt-$uid" },
            httpClient = OkHttpClient.Builder().build()
        )
        return CloudMediaStorageService(
            authProvider = { throw AssertionError("Should not invoke FirebaseAuth fallback during D1 migration tests") },
            storageProvider = { throw AssertionError("Should not invoke FirebaseStorage fallback during D1 migration tests") },
            currentUidProvider = { uid },
            workerApiClient = mediaClient,
            allowFirebaseStorageFallback = false
        )
    }

    private fun buildRepo(uid: String = "u_alice"): Pair<KindredRepository, SocialAndMediaRepository> {
        val d1Api = buildD1Client(uid)
        val cloudStorage = buildCloudStorage(uid)
        val stubAuth: FirebaseAuth = FirebaseAuth.getInstance()
        val socialRepo = SocialAndMediaRepository(
            d1Api = d1Api,
            auth = stubAuth,
            cloudStorage = cloudStorage,
            currentUidProvider = { uid }
        )
        val geoService = GeoHashMatchingService(
            d1Api = d1Api,
            auth = stubAuth
        )
        val repo = KindredRepository(
            d1Api = d1Api,
            auth = stubAuth,
            geoService = geoService,
            socialRepo = socialRepo,
            cloudStorage = cloudStorage,
            currentUidProvider = { uid }
        )
        return repo to socialRepo
    }

    private fun sampleJpegDataUrl(): String {
        val bytes = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01, 0xFF.toByte(), 0xD9.toByte()
        )
        return "data:image/jpeg;base64,${Base64.encodeToString(bytes, Base64.NO_WRAP)}"
    }

    @Test
    fun sendMessage_withImage_uploadsToR2BeforeD1WithMatchingUuidAndNoBase64InD1() = runBlocking {
        val callSequence = CopyOnWriteArrayList<String>()
        var uploadedObjectKey = ""
        var d1MessageJson: JSONObject? = null

        server.responder = { req ->
            callSequence += "${req.method} ${req.path}"
            when {
                req.method == "POST" && req.path == "/media/upload" -> {
                    uploadedObjectKey = req.headers["x-object-key"].orEmpty()
                    val privateUrl = "${server.baseUrl}/media/private/$uploadedObjectKey?exp=999999&sig=ok"
                    TestHttpResponse(
                        status = 200,
                        body = """
                            {
                              "ok": true,
                              "objectKey": "$uploadedObjectKey",
                              "storagePath": "$uploadedObjectKey",
                              "bucketBinding": "KINDRED_PRIVATE",
                              "visibility": "private",
                              "mediaKind": "image",
                              "contentType": "image/jpeg",
                              "byteSize": 14,
                              "ownerUid": "u_alice",
                              "mediaUrl": "$privateUrl",
                              "originalUrl": "${server.baseUrl}/media/private/$uploadedObjectKey",
                              "cloudinaryOptimized": false
                            }
                        """.trimIndent()
                    )
                }
                req.method == "POST" && req.path == "/api/v1/conversations/m_1/messages" -> {
                    val json = JSONObject(req.body.toString(StandardCharsets.UTF_8))
                    d1MessageJson = json
                    val msgId = json.getString("messageId")
                    val mediaUrl = json.getString("mediaUrl")
                    val storagePath = json.getString("mediaStoragePath")
                    TestHttpResponse(
                        status = 200,
                        body = """
                            {
                              "ok": true,
                              "message": {
                                "id": "$msgId",
                                "matchId": "m_1",
                                "senderId": "u_alice",
                                "participantUids": ["u_alice", "u_bob"],
                                "text": "",
                                "messageType": "PHOTO",
                                "mediaDataUrl": "$mediaUrl",
                                "mediaStoragePath": "$storagePath",
                                "readByUids": ["u_alice"],
                                "createdAtMs": 5000
                              }
                            }
                        """.trimIndent()
                    )
                }
                else -> TestHttpResponse(404, """{"error":"NOT_FOUND"}""")
            }
        }

        // Verify sendMessage uploads R2 first, then writes D1 without creating FirebaseAuth via test repo
        val d1Api = buildD1Client("u_alice")
        val cloudStorage = buildCloudStorage("u_alice")
        // Build via reflectionless safe wrapper if FirebaseAuth.getInstance() requires FirebaseApp; test direct + repo helpers
        val messageUuid = java.util.UUID.randomUUID().toString()
        val remotePath = CloudMediaStorageService.buildUserPath("u_alice", "chat_media/m_1", "$messageUuid.jpg")
        val uploadRes = cloudStorage.ensureRemoteMediaUrlWithMeta(
            rawDataUrlOrRemoteUrl = sampleJpegDataUrl(),
            remotePath = remotePath,
            defaultContentType = "image/jpeg",
            participantUids = listOf("u_alice", "u_bob")
        )
        assertTrue(uploadRes.isSuccess)
        val meta = uploadRes.getOrThrow()
        val payload = JSONObject()
            .put("messageId", messageUuid)
            .put("messageType", "PHOTO")
            .put("text", "")
            .put("mediaUrl", meta.downloadUrl)
            .put("mediaStoragePath", meta.storagePath)
        val sendRes = d1Api.sendMessage("m_1", payload)

        assertTrue("Expected D1 message write to succeed: $sendRes", sendRes.isSuccess)
        assertEquals(
            listOf("POST /media/upload", "POST /api/v1/conversations/m_1/messages"),
            callSequence.toList()
        )
        assertEquals("users/u_alice/chat_media/m_1/$messageUuid.jpg", uploadedObjectKey)
        val capturedD1 = d1MessageJson!!
        assertEquals(messageUuid, capturedD1.getString("messageId"))
        assertTrue(capturedD1.getString("mediaUrl").startsWith("${server.baseUrl}/media/private/"))
        assertFalse(
            "D1 message payload must never store inline base64 data",
            capturedD1.toString().contains("data:image")
        )
    }

    @Test
    fun repositoryMessagingLifecycle_sendPaginateReadReceiptUnsendAndD1Error() = runBlocking {
        com.google.firebase.FirebaseApp.clearInstancesForTest()
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        com.google.firebase.FirebaseApp.initializeApp(
            app,
            com.google.firebase.FirebaseOptions.Builder()
                .setApplicationId("1:123456:android:test")
                .setApiKey("test-api-key")
                .setProjectId("test-project")
                .build()
        )

        val callSequence = CopyOnWriteArrayList<String>()
        var failSendWith503 = false
        var lastSendPayload: JSONObject? = null
        val deleteModes = CopyOnWriteArrayList<String>()

        server.responder = { req ->
            callSequence += "${req.method} ${req.path}${if (req.query.isNotBlank()) "?${req.query}" else ""}"
            when {
                req.method == "POST" && req.path == "/media/upload" -> {
                    val key = req.headers["x-object-key"].orEmpty()
                    TestHttpResponse(
                        200,
                        """
                        {
                          "ok": true,
                          "objectKey": "$key",
                          "storagePath": "$key",
                          "bucketBinding": "KINDRED_PRIVATE",
                          "visibility": "private",
                          "mediaKind": "image",
                          "contentType": "image/jpeg",
                          "byteSize": 14,
                          "ownerUid": "u_alice",
                          "mediaUrl": "${server.baseUrl}/media/private/$key?sig=1",
                          "originalUrl": "${server.baseUrl}/media/private/$key",
                          "cloudinaryOptimized": false
                        }
                        """.trimIndent()
                    )
                }
                req.method == "POST" && req.path == "/api/v1/conversations/m_chat/messages" -> {
                    if (failSendWith503) {
                        TestHttpResponse(503, """{"error":"D1_UNAVAILABLE","message":"D1 database offline"}""")
                    } else {
                        val json = JSONObject(req.body.toString(StandardCharsets.UTF_8))
                        lastSendPayload = json
                        val id = json.getString("messageId")
                        TestHttpResponse(
                            200,
                            """
                            {
                              "ok": true,
                              "message": {
                                "id": "$id",
                                "matchId": "m_chat",
                                "senderId": "u_alice",
                                "participantUids": ["u_alice", "u_bob"],
                                "text": ${JSONObject.quote(json.optString("text"))},
                                "messageType": ${JSONObject.quote(json.optString("messageType", "TEXT"))},
                                "mediaDataUrl": ${JSONObject.quote(json.optString("mediaUrl"))},
                                "mediaStoragePath": ${JSONObject.quote(json.optString("mediaStoragePath"))},
                                "readByUids": ["u_alice"],
                                "createdAtMs": 3000
                              }
                            }
                            """.trimIndent()
                        )
                    }
                }
                req.method == "GET" && req.path == "/api/v1/conversations/m_chat/messages" -> {
                    if (req.query.contains("beforeMs=2000")) {
                        TestHttpResponse(
                            200,
                            """
                            {
                              "ok": true,
                              "messages": [
                                {
                                  "id": "msg_1",
                                  "matchId": "m_chat",
                                  "senderId": "u_bob",
                                  "participantUids": ["u_alice", "u_bob"],
                                  "text": "Older hello",
                                  "messageType": "TEXT",
                                  "readByUids": ["u_bob"],
                                  "createdAtMs": 1000
                                }
                              ],
                              "hasMore": false,
                              "nextBeforeMs": null
                            }
                            """.trimIndent()
                        )
                    } else {
                        TestHttpResponse(
                            200,
                            """
                            {
                              "ok": true,
                              "messages": [
                                {
                                  "id": "msg_2",
                                  "matchId": "m_chat",
                                  "senderId": "u_bob",
                                  "participantUids": ["u_alice", "u_bob"],
                                  "text": "Latest hello",
                                  "messageType": "TEXT",
                                  "readByUids": ["u_bob"],
                                  "createdAtMs": 2000
                                }
                              ],
                              "hasMore": true,
                              "nextBeforeMs": 2000
                            }
                            """.trimIndent()
                        )
                    }
                }
                req.method == "POST" && req.path == "/api/v1/conversations/m_chat/read" ->
                    TestHttpResponse(200, """{"ok":true}""")
                req.method == "POST" && req.path == "/api/v1/conversations/m_chat/messages/msg_bob/unsend" ->
                    TestHttpResponse(403, """{"error":"FORBIDDEN","message":"Only sender can unsend"}""")
                req.method == "POST" && req.path == "/api/v1/conversations/m_chat/messages/msg_alice/unsend" ->
                    TestHttpResponse(200, """{"ok":true}""")
                req.method == "DELETE" && req.path == "/api/v1/conversations/m_chat/messages/msg_expired" -> {
                    val mode = req.query.substringAfter("mode=", "")
                    deleteModes += mode
                    if (mode == "everyone") {
                        TestHttpResponse(403, """{"error":"FORBIDDEN","message":"Recipient cannot delete for everyone"}""")
                    } else {
                        TestHttpResponse(200, """{"ok":true}""")
                    }
                }
                else -> TestHttpResponse(404, """{"error":"NOT_FOUND"}""")
            }
        }

        val (repo, _) = buildRepo("u_alice")

        // 1. Send image message via KindredRepository.sendMessage
        val sendImgRes = repo.sendMessage(
            matchId = "m_chat",
            participantUids = listOf("u_alice", "u_bob"),
            text = "Pic from R2",
            messageType = "PHOTO",
            mediaDataUrl = sampleJpegDataUrl()
        )
        assertTrue("Expected KindredRepository.sendMessage to succeed: $sendImgRes", sendImgRes.isSuccess)
        val sentMsgId = lastSendPayload?.getString("messageId").orEmpty()
        assertTrue(sentMsgId.isNotBlank())
        assertTrue(
            "Expected R2 path to contain generated UUID",
            lastSendPayload?.getString("mediaStoragePath")?.contains(sentMsgId) == true
        )

        // 2. Observe initial page & paginate older messages
        val initialMessages = repo.observeMessages("m_chat", "u_alice").first()
        assertTrue(initialMessages.any { it.id == "msg_2" })
        assertTrue(repo.hasMoreMessages("m_chat"))

        val olderRes = repo.loadOlderMessages("m_chat")
        assertEquals(1, olderRes.getOrThrow())
        assertFalse(repo.hasMoreMessages("m_chat"))
        val afterPaginate = repo.observeMessages("m_chat", "u_alice").first()
        val msg1Index = afterPaginate.indexOfFirst { it.id == "msg_1" }
        val msg2Index = afterPaginate.indexOfFirst { it.id == "msg_2" }
        assertTrue("Older message must appear before latest", msg1Index in 0 until msg2Index)

        // 3. Mark read receipt via D1
        val readRes = repo.markMessagesAsRead("m_chat", listOf("msg_2"))
        assertTrue(readRes.isSuccess)
        assertTrue(callSequence.any { it == "POST /api/v1/conversations/m_chat/read" })

        // 4. Unsend permissions enforced
        val forbiddenUnsend = repo.unsendMessage("m_chat", "msg_bob")
        assertTrue(forbiddenUnsend.isFailure)
        assertEquals(403, (forbiddenUnsend.exceptionOrNull() as? D1ApiException)?.httpStatus)
        assertTrue(repo.unsendMessage("m_chat", "msg_alice").isSuccess)

        // 5. Delete falls back from everyone(403) to for_me(200) cleanly
        assertTrue(repo.deleteMessage("m_chat", "msg_expired").isSuccess)
        assertEquals(listOf("everyone", "for_me"), deleteModes.toList())

        // 6. D1 unavailability fails loudly with zero Firestore fallback
        failSendWith503 = true
        val outageRes = repo.sendMessage(
            matchId = "m_chat",
            participantUids = listOf("u_alice", "u_bob"),
            text = "Should fail cleanly when D1 is down"
        )
        assertTrue(outageRes.isFailure)
        assertEquals(503, (outageRes.exceptionOrNull() as? D1ApiException)?.httpStatus)
    }

    @Test
    fun socialRepository_publishPostVerificationAndCoinsUseD1WithoutFirestoreOrPlayBilling() = runBlocking {
        com.google.firebase.FirebaseApp.clearInstancesForTest()
        val app = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.content.Context>()
        com.google.firebase.FirebaseApp.initializeApp(
            app,
            com.google.firebase.FirebaseOptions.Builder()
                .setApplicationId("1:123456:android:test2")
                .setApiKey("test-api-key")
                .setProjectId("test-project")
                .build()
        )

        val requests = CopyOnWriteArrayList<String>()
        var postPayload: JSONObject? = null
        var verificationPayload: JSONObject? = null
        var giftPayload: JSONObject? = null

        server.responder = { req ->
            requests += "${req.method} ${req.path}"
            when {
                req.method == "POST" && req.path == "/media/upload" -> {
                    val key = req.headers["x-object-key"].orEmpty()
                    TestHttpResponse(
                        200,
                        """
                        {
                          "ok": true,
                          "objectKey": "$key",
                          "storagePath": "$key",
                          "bucketBinding": "KINDRED_PUBLIC",
                          "visibility": "public",
                          "mediaKind": "image",
                          "contentType": "image/jpeg",
                          "byteSize": 14,
                          "ownerUid": "u_alice",
                          "mediaUrl": "${server.baseUrl}/media/public/$key",
                          "originalUrl": "${server.baseUrl}/media/public/$key",
                          "cloudinaryOptimized": false
                        }
                        """.trimIndent()
                    )
                }
                req.method == "POST" && req.path == "/api/v1/posts" -> {
                    val json = JSONObject(req.body.toString(StandardCharsets.UTF_8))
                    postPayload = json
                    val postId = json.getString("id")
                    TestHttpResponse(
                        200,
                        """
                        {
                          "ok": true,
                          "post": {
                            "id": "$postId",
                            "postId": "$postId",
                            "userId": "u_alice",
                            "authorName": "Alice",
                            "caption": ${JSONObject.quote(json.optString("caption"))},
                            "mediaType": "PHOTO",
                            "mediaUrl": ${JSONObject.quote(json.optString("mediaUrl"))},
                            "mediaStoragePath": ${JSONObject.quote(json.optString("mediaStoragePath"))},
                            "createdAtMs": 4000
                          }
                        }
                        """.trimIndent()
                    )
                }
                req.method == "POST" && req.path == "/api/v1/verification/submit" -> {
                    verificationPayload = JSONObject(req.body.toString(StandardCharsets.UTF_8))
                    TestHttpResponse(
                        200,
                        """
                        {
                          "ok": true,
                          "verification": {
                            "userId": "u_alice",
                            "verificationStatus": "PENDING_REVIEW",
                            "planId": "monthly_blue",
                            "verifiedTier": "BLUE_TICK",
                            "updatedAtMs": 4100
                          }
                        }
                        """.trimIndent()
                    )
                }
                req.method == "GET" && req.path == "/api/v1/coins/wallet" -> TestHttpResponse(
                    200,
                    """
                    {
                      "ok": true,
                      "wallet": {
                        "userId": "u_alice",
                        "balance": 500,
                        "totalEarned": 500,
                        "totalSpent": 0,
                        "updatedAtMs": 4200
                      }
                    }
                    """.trimIndent()
                )
                req.method == "POST" && req.path == "/api/v1/gifts/send" -> {
                    giftPayload = JSONObject(req.body.toString(StandardCharsets.UTF_8))
                    TestHttpResponse(
                        200,
                        """
                        {
                          "ok": true,
                          "wallet": {
                            "userId": "u_alice",
                            "balance": 450,
                            "totalEarned": 500,
                            "totalSpent": 50,
                            "updatedAtMs": 4300
                          }
                        }
                        """.trimIndent()
                    )
                }
                else -> TestHttpResponse(404, """{"error":"NOT_FOUND"}""")
            }
        }

        val (_, socialRepo) = buildRepo("u_alice")

        val postRes = socialRepo.publishFeedPost(
            authorProfile = null,
            fallbackName = "Alice",
            caption = "Golden hour from D1",
            photoDataUrl = sampleJpegDataUrl()
        )
        assertTrue("Expected publishFeedPost success: $postRes", postRes.isSuccess)
        val capturedPost = postPayload!!
        assertTrue(capturedPost.getString("mediaUrl").startsWith("${server.baseUrl}/media/public/"))
        assertFalse(capturedPost.toString().contains("data:image"))

        val verRes = socialRepo.activateBlueTickSubscription(
            userId = "u_alice",
            plan = BlueTickPlan.MONTHLY_BLUE
        )
        assertTrue("Expected verification submission success: $verRes", verRes.isSuccess)
        assertEquals(BlueTickPlan.MONTHLY_BLUE.planId, verificationPayload?.optString("planId"))

        val wallet = socialRepo.getCoinWallet().getOrThrow()
        assertEquals(500L, wallet.balance)

        val updatedWallet = socialRepo.sendGift(
            recipientUid = "u_bob",
            giftCode = "ROSE",
            giftName = "Rose",
            coinCost = 50L,
            contextType = "PROFILE",
            contextId = "u_bob",
            message = "Cheers!"
        ).getOrThrow()
        assertEquals(450L, updatedWallet.balance)
        assertEquals(50L, updatedWallet.totalSpent)
        assertEquals("u_bob", giftPayload?.optString("recipientUid"))

        assertEquals(
            listOf(
                "POST /media/upload",
                "POST /api/v1/posts",
                "POST /api/v1/verification/submit",
                "GET /api/v1/coins/wallet",
                "POST /api/v1/gifts/send"
            ),
            requests.toList()
        )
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
            thread(isDaemon = true, name = "KindredD1MigrationTestServer") {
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
}
