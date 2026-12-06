const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const ALICE_UID = "alice_123";
const BOB_UID = "bob_456";
const CHARLIE_UID = "charlie_789";

const [emulatorHost, emulatorPortStr] = (
  process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085"
).split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

const SAMPLE_SHA256 = "a".repeat(64);
const OTHER_SHA256 = "b".repeat(64);

function pastDate(msOffset = 2000) {
  return new Date(Date.now() - msOffset);
}

function makePrivateUser(uid, created = pastDate(5000)) {
  return {
    userId: uid,
    email: `${uid}@example.com`,
    interestedIn: "Everyone",
    minAgePref: 21,
    maxAgePref: 38,
    maxDistanceKm: 50,
    exactLatitude: 37.7749,
    exactLongitude: -122.4194,
    createdAt: created,
    updatedAt: created,
  };
}

function makePublicProfile(uid, created = pastDate(5000)) {
  return {
    userId: uid,
    displayName: uid === ALICE_UID ? "Alice" : "Bob",
    age: 27,
    gender: uid === ALICE_UID ? "Woman" : "Man",
    bio: "Coffee walks, architecture, and weekend trail runs.",
    coarseLatitude: 37.77,
    coarseLongitude: -122.42,
    geohash: "9q8yyk8",
    geohash3: "9q8",
    geohash4: "9q8y",
    interests: ["Coffee", "Hiking", "Photography"],
    avatarSeed: uid,
    discoverable: true,
    createdAt: created,
    updatedAt: created,
  };
}

function makeGeoCellProfile(uid, cellId, created = pastDate(5000)) {
  return {
    userId: uid,
    geohash: "9q8yyk8",
    cellPrecision: cellId.length,
    displayName: uid === ALICE_UID ? "Alice" : "Bob",
    age: 27,
    gender: uid === ALICE_UID ? "Woman" : "Man",
    bio: "Coffee walks, architecture, and weekend trail runs.",
    coarseLatitude: 37.77,
    coarseLongitude: -122.42,
    interests: ["Coffee", "Hiking", "Photography"],
    avatarSeed: uid,
    discoverable: true,
    createdAt: created,
    updatedAt: created,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated requests are denied across all collections including geoCells", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("publicProfiles").where("discoverable", "==", true).get());
  await assertFails(unauthDb.collection("geoCells").doc("9q8y").collection("profiles").where("discoverable", "==", true).get());
  await assertFails(unauthDb.collection("swipes").where("fromUserId", "==", ALICE_UID).get());
  await assertFails(unauthDb.collection("matches").where("participantUids", "array-contains", ALICE_UID).get());
});

test("Private users collection enforces owner-only PII isolation and immutable createdAt", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = pastDate(10000);

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).set(makePrivateUser(ALICE_UID, created))
  );

  await assertFails(bobDb.collection("users").doc(ALICE_UID).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).update({
      maxDistanceKm: 100,
      updatedAt: pastDate(1000),
    })
  );

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).update({
      maxDistanceKm: 80,
      hideOnlineStatus: true,
      updatedAt: pastDate(1000),
    })
  );

  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      createdAt: pastDate(500),
      updatedAt: pastDate(500),
    })
  );
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).update({
      isAdmin: true,
      updatedAt: pastDate(500),
    })
  );
});

test("GeoHash cells enforce prefix parity, discoverable list filtering, and owner-only writes", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = pastDate(10000);

  // Alice indexes herself into precision-4 and precision-3 GeoHash cells
  await assertSucceeds(
    aliceDb.collection("geoCells").doc("9q8y").collection("profiles").doc(ALICE_UID)
      .set(makeGeoCellProfile(ALICE_UID, "9q8y", created))
  );
  await assertSucceeds(
    aliceDb.collection("geoCells").doc("9q8").collection("profiles").doc(ALICE_UID)
      .set(makeGeoCellProfile(ALICE_UID, "9q8", created))
  );

  // Spoofing into a non-matching GeoHash cell (e.g. Tokyo "xn76") must FAIL
  await assertFails(
    aliceDb.collection("geoCells").doc("xn76").collection("profiles").doc(ALICE_UID)
      .set(makeGeoCellProfile(ALICE_UID, "xn76", created))
  );

  // Unfiltered list on geoCells fails; filtered discoverable==true succeeds
  await assertFails(
    bobDb.collection("geoCells").doc("9q8y").collection("profiles").get()
  );
  await assertSucceeds(
    bobDb.collection("geoCells").doc("9q8y").collection("profiles")
      .where("discoverable", "==", true)
      .get()
  );

  // Bob cannot overwrite or delete Alice's GeoCell entry
  await assertFails(
    bobDb.collection("geoCells").doc("9q8y").collection("profiles").doc(ALICE_UID).delete()
  );
});

test("Public profiles enforce owner-only writes, discoverable list filtering, and suspend-flag protection", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const created = pastDate(10000);

  await assertSucceeds(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created))
  );
  await assertSucceeds(
    aliceDb.collection("geoCells").doc("9q8y").collection("profiles").doc(ALICE_UID)
      .set(makeGeoCellProfile(ALICE_UID, "9q8y", created))
  );

  await assertFails(bobDb.collection("publicProfiles").get());
  await assertSucceeds(
    bobDb.collection("publicProfiles").where("discoverable", "==", true).get()
  );

  // User cannot self-suspend or modify another user's public profile
  await assertFails(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      suspended: true,
      updatedAt: pastDate(1000),
    })
  );
  await assertFails(
    bobDb.collection("publicProfiles").doc(ALICE_UID).update({
      bio: "Hijacked bio",
      updatedAt: pastDate(1000),
    })
  );
  await assertSucceeds(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      bio: "Updated bio for coffee and architecture.",
      updatedAt: pastDate(900),
    })
  );
});

test("Swipes, atomic mutual matches, and real-time chat isolation", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const adminDb = context.firestore();
    const created = pastDate(20000);
    await adminDb.collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created));
    await adminDb.collection("publicProfiles").doc(BOB_UID).set(makePublicProfile(BOB_UID, created));
    await adminDb.collection("publicProfiles").doc(CHARLIE_UID).set(makePublicProfile(CHARLIE_UID, created));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();

  await assertSucceeds(
    aliceDb.collection("swipes").doc(`${ALICE_UID}_${BOB_UID}`).set({
      fromUserId: ALICE_UID,
      toUserId: BOB_UID,
      direction: "LIKE",
      createdAt: pastDate(5000),
    })
  );

  await assertFails(
    aliceDb.collection("matches").doc(`${ALICE_UID}_${BOB_UID}`).set({
      participantUids: [ALICE_UID, BOB_UID],
      createdBy: ALICE_UID,
      createdAt: pastDate(4000),
      updatedAt: pastDate(4000),
    })
  );

  await assertSucceeds(
    bobDb.collection("swipes").where("toUserId", "==", BOB_UID).get()
  );

  const matchId = `${ALICE_UID}_${BOB_UID}`;
  const matchTs = pastDate(3000);
  const matchBatch = bobDb.batch();
  matchBatch.set(bobDb.collection("swipes").doc(`${BOB_UID}_${ALICE_UID}`), {
    fromUserId: BOB_UID,
    toUserId: ALICE_UID,
    direction: "LIKE",
    createdAt: matchTs,
  });
  matchBatch.set(bobDb.collection("matches").doc(matchId), {
    participantUids: [ALICE_UID, BOB_UID],
    createdBy: BOB_UID,
    createdAt: matchTs,
    updatedAt: matchTs,
  });
  await assertSucceeds(matchBatch.commit());

  await assertFails(charlieDb.collection("matches").doc(matchId).get());
  await assertFails(
    charlieDb.collection("matches").doc(matchId).collection("messages").doc("msg_bad").set({
      matchId,
      senderId: CHARLIE_UID,
      participantUids: [ALICE_UID, BOB_UID],
      text: "Intruder message",
      messageType: "TEXT",
      createdAt: pastDate(1000),
    })
  );

  const chatTs = pastDate(1000);
  const msgBatch = aliceDb.batch();
  msgBatch.set(
    aliceDb.collection("matches").doc(matchId).collection("messages").doc("msg_1"),
    {
      matchId,
      senderId: ALICE_UID,
      participantUids: [ALICE_UID, BOB_UID],
      text: "Hey Bob! Loved your photography photos.",
      messageType: "TEXT",
      createdAt: chatTs,
    }
  );
  msgBatch.update(aliceDb.collection("matches").doc(matchId), {
    lastMessageText: "Hey Bob! Loved your photography photos.",
    lastMessageSenderId: ALICE_UID,
    lastMessageAt: chatTs,
    updatedAt: chatTs,
  });
  await assertSucceeds(msgBatch.commit());

  await assertSucceeds(
    bobDb.collection("matches").doc(matchId).collection("messages")
      .where("participantUids", "array-contains", BOB_UID)
      .get()
  );
});

test("Presence tracking enforces owner-only writes, hides status flag, allows signed-in active listing, and denies unauth", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  await assertFails(unauthDb.collection("presence").doc(ALICE_UID).get());
  await assertFails(unauthDb.collection("presence").get());
  await assertSucceeds(bobDb.collection("presence").get());

  // Alice creates her online presence document
  await assertSucceeds(
    aliceDb.collection("presence").doc(ALICE_UID).set({
      userId: ALICE_UID,
      online: true,
      hideOnlineStatus: false,
      lastSeenAt: pastDate(1000),
      updatedAt: pastDate(1000),
    })
  );

  // Bob can read Alice's specific presence doc
  await assertSucceeds(bobDb.collection("presence").doc(ALICE_UID).get());

  // Bob cannot modify Alice's presence
  await assertFails(
    bobDb.collection("presence").doc(ALICE_UID).set({
      userId: ALICE_UID,
      online: false,
      lastSeenAt: pastDate(500),
      updatedAt: pastDate(500),
    })
  );

  // Alice transitions offline and toggles hideOnlineStatus
  await assertSucceeds(
    aliceDb.collection("presence").doc(ALICE_UID).set({
      userId: ALICE_UID,
      online: false,
      hideOnlineStatus: true,
      lastSeenAt: pastDate(200),
      updatedAt: pastDate(200),
    })
  );

  // Extra fields are rejected
  await assertFails(
    aliceDb.collection("presence").doc(ALICE_UID).set({
      userId: ALICE_UID,
      online: true,
      lastSeenAt: pastDate(100),
      updatedAt: pastDate(100),
      adminFlag: true,
    })
  );
});

test("FCM tokens enforce strict owner-only registration and platform constraints", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const tokenDoc = "tok_device_001";

  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("fcmTokens").doc(tokenDoc).set({
      userId: ALICE_UID,
      token: "fcm_sample_token_abcdef_1234567890",
      platform: "android",
      updatedAt: pastDate(500),
    })
  );

  // Bob cannot read or overwrite Alice's FCM token
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("fcmTokens").doc(tokenDoc).get());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("fcmTokens").doc(tokenDoc).set({
      userId: ALICE_UID,
      token: "hijacked_token_abcdef_1234567890",
      platform: "android",
      updatedAt: pastDate(300),
    })
  );
});

test("User blocks enforce owner creation, block swipes/messages between users, and allow unblock by blocker", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const adminDb = context.firestore();
    const created = pastDate(20000);
    await adminDb.collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created));
    await adminDb.collection("publicProfiles").doc(BOB_UID).set(makePublicProfile(BOB_UID, created));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();

  const blockId = `${ALICE_UID}_${BOB_UID}`;
  await assertSucceeds(
    aliceDb.collection("blocks").doc(blockId).set({
      blockerUid: ALICE_UID,
      blockedUid: BOB_UID,
      reason: "Safety preference",
      createdAt: pastDate(2000),
    })
  );

  // Third party cannot inspect block records
  await assertFails(charlieDb.collection("blocks").doc(blockId).get());

  // Blocked participant CAN query blocks where blockedUid == self, or read specific doc
  await assertSucceeds(bobDb.collection("blocks").where("blockedUid", "==", BOB_UID).get());
  await assertSucceeds(aliceDb.collection("blocks").where("blockerUid", "==", ALICE_UID).get());

  // Bob cannot swipe on Alice after being blocked
  await assertFails(
    bobDb.collection("swipes").doc(`${BOB_UID}_${ALICE_UID}`).set({
      fromUserId: BOB_UID,
      toUserId: ALICE_UID,
      direction: "LIKE",
      createdAt: pastDate(1000),
    })
  );

  // Bob cannot delete Alice's block, only Alice can unblock
  await assertFails(bobDb.collection("blocks").doc(blockId).delete());
  await assertSucceeds(aliceDb.collection("blocks").doc(blockId).delete());

  // After unblocking, swipe works again
  await assertSucceeds(
    bobDb.collection("swipes").doc(`${BOB_UID}_${ALICE_UID}`).set({
      fromUserId: BOB_UID,
      toUserId: ALICE_UID,
      direction: "LIKE",
      createdAt: pastDate(500),
    })
  );
});

test("Chat read receipts, typing indicators, disappearing timers, and call signaling enforce participant isolation", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const adminDb = context.firestore();
    const created = pastDate(20000);
    await adminDb.collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created));
    await adminDb.collection("publicProfiles").doc(BOB_UID).set(makePublicProfile(BOB_UID, created));
    await adminDb.collection("swipes").doc(`${ALICE_UID}_${BOB_UID}`).set({
      fromUserId: ALICE_UID,
      toUserId: BOB_UID,
      direction: "LIKE",
      createdAt: created,
    });
    await adminDb.collection("swipes").doc(`${BOB_UID}_${ALICE_UID}`).set({
      fromUserId: BOB_UID,
      toUserId: ALICE_UID,
      direction: "LIKE",
      createdAt: created,
    });
    await adminDb.collection("matches").doc(`${ALICE_UID}_${BOB_UID}`).set({
      participantUids: [ALICE_UID, BOB_UID],
      createdBy: ALICE_UID,
      createdAt: created,
      updatedAt: created,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();
  const matchId = `${ALICE_UID}_${BOB_UID}`;

  // Alice sends a disappearing photo message
  const msgRef = aliceDb.collection("matches").doc(matchId).collection("messages").doc("msg_photo_1");
  await assertSucceeds(
    msgRef.set({
      matchId,
      senderId: ALICE_UID,
      participantUids: [ALICE_UID, BOB_UID],
      text: "Sunset coffee view",
      messageType: "PHOTO",
      mediaDataUrl: "data:image/jpeg;base64,SAMPLE_DATA",
      readByUids: [ALICE_UID],
      disappearingSeconds: 30,
      viewOnce: true,
      openedByRecipient: false,
      createdAt: pastDate(1500),
    })
  );

  // Bob marks the message read and opened
  await assertSucceeds(
    bobDb.collection("matches").doc(matchId).collection("messages").doc("msg_photo_1").update({
      readByUids: [ALICE_UID, BOB_UID],
      readAt: pastDate(500),
      openedByRecipient: true,
      expiresAtMs: Date.now() + 10000,
    })
  );

  // Bob cannot rewrite the original message text when updating read receipt
  await assertFails(
    bobDb.collection("matches").doc(matchId).collection("messages").doc("msg_photo_1").update({
      text: "Tampered text",
      readByUids: [ALICE_UID, BOB_UID],
    })
  );

  // Alice updates typing indicator; Charlie cannot spoof typing
  await assertSucceeds(
    aliceDb.collection("matches").doc(matchId).collection("typing").doc(ALICE_UID).set({
      matchId,
      userId: ALICE_UID,
      isTyping: true,
      updatedAt: pastDate(400),
    })
  );
  await assertFails(
    bobDb.collection("matches").doc(matchId).collection("typing").doc(ALICE_UID).set({
      matchId,
      userId: ALICE_UID,
      isTyping: false,
      updatedAt: pastDate(300),
    })
  );

  // Alice initiates an in-app video call; Bob answers it; Charlie is denied
  const callRef = aliceDb.collection("matches").doc(matchId).collection("calls").doc("call_001");
  await assertSucceeds(
    callRef.set({
      matchId,
      callerUid: ALICE_UID,
      calleeUid: BOB_UID,
      participantUids: [ALICE_UID, BOB_UID],
      callType: "VIDEO",
      status: "RINGING",
      callerMuted: false,
      calleeMuted: false,
      callerCameraOn: true,
      calleeCameraOn: true,
      createdAt: pastDate(400),
      updatedAt: pastDate(400),
    })
  );
  await assertSucceeds(
    bobDb.collection("matches").doc(matchId).collection("calls").doc("call_001").update({
      status: "ACTIVE",
      updatedAt: pastDate(200),
    })
  );
  await assertFails(
    charlieDb.collection("matches").doc(matchId).collection("calls").doc("call_001").get()
  );

  // Audio chunk streaming is participant-only and senderUid must match auth.uid
  const chunkRef = aliceDb.collection("matches").doc(matchId).collection("calls").doc("call_001").collection("audioChunks").doc("chunk_alice_0");
  await assertSucceeds(
    chunkRef.set({
      matchId,
      callId: "call_001",
      senderUid: ALICE_UID,
      participantUids: [ALICE_UID, BOB_UID],
      seq: 0,
      sampleRateHz: 8000,
      audioBase64: "AQIDBA==",
      createdAt: pastDate(100),
    })
  );
  await assertSucceeds(
    bobDb.collection("matches").doc(matchId).collection("calls").doc("call_001").collection("audioChunks").doc("chunk_alice_0").get()
  );
  await assertFails(
    charlieDb.collection("matches").doc(matchId).collection("calls").doc("call_001").collection("audioChunks").doc("chunk_alice_0").get()
  );

  // Alice can attach long/high-resolution video clips via chunked subcollections
  await assertSucceeds(
    aliceDb.collection("matches").doc(matchId).collection("messages").doc("msg_video_long").set({
      matchId,
      senderId: ALICE_UID,
      participantUids: [ALICE_UID, BOB_UID],
      text: "Full concert clip",
      messageType: "VIDEO",
      thumbnailDataUrl: "data:image/jpeg;base64,THUMB",
      mediaMimeType: "video/mp4",
      mediaDurationSec: 185,
      mediaChunkCount: 3,
      mediaByteSize: 1500000,
      readByUids: [ALICE_UID],
      createdAt: pastDate(50),
    })
  );
  await assertSucceeds(
    aliceDb.collection("matches").doc(matchId).collection("messages").doc("msg_video_long")
      .collection("mediaChunks").doc("0").set({
        ownerUid: ALICE_UID,
        participantUids: [ALICE_UID, BOB_UID],
        seq: 0,
        dataBase64: "AAAAIGZ0eXBpc29t",
        createdAt: pastDate(45),
      })
  );
  await assertFails(
    charlieDb.collection("matches").doc(matchId).collection("messages").doc("msg_video_long")
      .collection("mediaChunks").doc("0").get()
  );

  // Replies, Delete for Me, Unsend for Everyone, and Call videoFrames streaming
  await assertSucceeds(
    bobDb.collection("matches").doc(matchId).collection("messages").doc("msg_reply_1").set({
      matchId,
      senderId: BOB_UID,
      participantUids: [ALICE_UID, BOB_UID],
      text: "That view looks unreal!",
      messageType: "TEXT",
      replyToMessageId: "msg_photo_1",
      replyToSenderId: ALICE_UID,
      replyToText: "Sunset coffee view",
      replyToType: "PHOTO",
      readByUids: [BOB_UID],
      createdAt: pastDate(35),
    })
  );
  await assertSucceeds(
    aliceDb.collection("matches").doc(matchId).collection("messages").doc("msg_reply_1").update({
      deletedForUids: [ALICE_UID],
    })
  );
  await assertSucceeds(
    bobDb.collection("matches").doc(matchId).collection("messages").doc("msg_reply_1").update({
      unsent: true,
      unsentAt: pastDate(10),
      text: "Message unsent",
    })
  );
  // Alice cannot unsend Bob's message
  await assertFails(
    aliceDb.collection("matches").doc(matchId).collection("messages").doc("msg_reply_1").update({
      unsent: true,
      unsentAt: pastDate(5),
      text: "Message unsent",
    })
  );

  // Live Call Video Frame streaming
  await assertSucceeds(
    aliceDb.collection("matches").doc(matchId).collection("calls").doc("call_001")
      .collection("videoFrames").doc(`${ALICE_UID}_latest`).set({
        matchId,
        callId: "call_001",
        senderUid: ALICE_UID,
        participantUids: [ALICE_UID, BOB_UID],
        seq: 1,
        frameBase64: "AQIDBAUG",
        createdAt: pastDate(10),
      })
  );
  await assertSucceeds(
    bobDb.collection("matches").doc(matchId).collection("calls").doc("call_001")
      .collection("videoFrames").doc(`${ALICE_UID}_latest`).get()
  );
  await assertFails(
    charlieDb.collection("matches").doc(matchId).collection("calls").doc("call_001")
      .collection("videoFrames").doc(`${ALICE_UID}_latest`).get()
  );
});

test("Moderation reports enforce reporter identity, disallow self-reporting, and allow admin resolution", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const adminDb = context.firestore();
    const created = pastDate(20000);
    await adminDb.collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created));
    await adminDb.collection("publicProfiles").doc(BOB_UID).set(makePublicProfile(BOB_UID, created));
    await adminDb.collection("admins").doc(CHARLIE_UID).set({ role: "admin" });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieAdminDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();

  const reportId = "rep_001";
  await assertSucceeds(
    aliceDb.collection("reports").doc(reportId).set({
      reporterUid: ALICE_UID,
      reportedUid: BOB_UID,
      reason: "Harassment or abusive messages",
      details: "Sent unsolicited inappropriate message.",
      sourceSurface: "CHAT",
      matchId: `${ALICE_UID}_${BOB_UID}`,
      status: "OPEN",
      createdAt: pastDate(500),
    })
  );

  // Self-report fails
  await assertFails(
    aliceDb.collection("reports").doc("rep_self").set({
      reporterUid: ALICE_UID,
      reportedUid: ALICE_UID,
      reason: "Fake profile",
      sourceSurface: "PROFILE",
      createdAt: pastDate(400),
    })
  );

  // Reporter can view own report; reported user cannot read or alter it
  await assertSucceeds(aliceDb.collection("reports").where("reporterUid", "==", ALICE_UID).get());
  await assertFails(bobDb.collection("reports").doc(reportId).get());
  await assertFails(aliceDb.collection("reports").doc(reportId).delete());

  // Admin can resolve reports and suspend/reinstate reported profile
  await assertSucceeds(charlieAdminDb.collection("reports").get());
  await assertSucceeds(
    charlieAdminDb.collection("reports").doc(reportId).update({
      status: "RESOLVED",
      resolvedBy: CHARLIE_UID,
      resolvedAt: pastDate(100),
    })
  );
  await assertSucceeds(
    charlieAdminDb.collection("publicProfiles").doc(BOB_UID).update({
      suspended: true,
      discoverable: false,
      updatedAt: pastDate(100),
    })
  );
});

test("Social features: up to 12 photos, friends, views, likes, favorites, stories, and video posts", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const adminDb = context.firestore();
    const created = pastDate(20000);
    await adminDb.collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created));
    await adminDb.collection("publicProfiles").doc(BOB_UID).set(makePublicProfile(BOB_UID, created));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  // Up to 12 profile photos + privacy settings
  const sixPhotos = Array.from({ length: 6 }, (_, i) => `data:image/jpeg;base64,PHOTO_${i}`);
  await assertSucceeds(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      profilePhotos: sixPhotos,
      photosVisibility: "MATCHES_AND_FRIENDS",
      videosVisibility: "EVERYONE",
      infoVisibility: "FRIENDS_ONLY",
      updatedAt: pastDate(1000),
    })
  );

  // Profile showcase video
  await assertSucceeds(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).collection("videos").doc("vid_1").set({
      userId: ALICE_UID,
      caption: "Hike at sunrise",
      mediaDataUrl: "data:video/mp4;base64,AAA",
      mediaDurationSec: 45,
      chunkCount: 0,
      createdAt: pastDate(900),
    })
  );

  // Friend request -> Accept -> Friendship -> Remove friend
  const reqId = `${ALICE_UID}_${BOB_UID}`;
  const friendId = `${ALICE_UID}_${BOB_UID}`;
  await assertSucceeds(
    aliceDb.collection("friendRequests").doc(reqId).set({
      fromUid: ALICE_UID,
      toUid: BOB_UID,
      status: "PENDING",
      createdAt: pastDate(800),
      updatedAt: pastDate(800),
    })
  );
  await assertSucceeds(
    bobDb.collection("friendRequests").doc(reqId).update({
      status: "ACCEPTED",
      updatedAt: pastDate(700),
    })
  );
  await assertSucceeds(
    bobDb.collection("friendships").doc(friendId).set({
      participantUids: [ALICE_UID, BOB_UID],
      createdBy: BOB_UID,
      createdAt: pastDate(700),
    })
  );
  await assertSucceeds(aliceDb.collection("friendships").doc(friendId).delete());

  // Profile views, likes, and owner-only favorites
  await assertSucceeds(
    aliceDb.collection("profileViews").doc(`${ALICE_UID}_${BOB_UID}`).set({
      viewerUid: ALICE_UID,
      targetUid: BOB_UID,
      viewerName: "Alice",
      viewedAt: pastDate(600),
    })
  );
  await assertSucceeds(
    bobDb.collection("profileViews").where("targetUid", "==", BOB_UID).get()
  );
  await assertSucceeds(
    aliceDb.collection("profileLikes").doc(`${ALICE_UID}_${BOB_UID}`).set({
      fromUid: ALICE_UID,
      toUid: BOB_UID,
      createdAt: pastDate(500),
    })
  );
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("favorites").doc(BOB_UID).set({
      userId: ALICE_UID,
      targetUid: BOB_UID,
      displayName: "Bob",
      createdAt: pastDate(400),
    })
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("favorites").doc(BOB_UID).get()
  );

  // Stories & Video Feed Posts (mirror Kotlin SocialAndMediaRepository.postPhotoStory with expiresAt)
  await assertSucceeds(
    aliceDb.collection("stories").doc("story_1").set({
      userId: ALICE_UID,
      authorName: "Alice",
      mediaType: "PHOTO",
      mediaDataUrl: "data:image/jpeg;base64,STORY",
      caption: "Coffee stop",
      mediaDurationSec: 0,
      chunkCount: 0,
      viewerUids: [ALICE_UID],
      expiresAt: new Date(Date.now() + 86400000),
      expiresAtMs: Date.now() + 86400000,
      createdAt: pastDate(300),
    })
  );
  await assertSucceeds(
    bobDb.collection("stories").doc("story_1").update({
      viewerUids: [ALICE_UID, BOB_UID],
    })
  );
  await assertSucceeds(
    aliceDb.collection("highlights").doc("hl_1").set({
      userId: ALICE_UID,
      title: "Travel",
      coverUrl: "data:image/jpeg;base64,COVER",
      storyItems: [
        {
          id: "story_1",
          userId: ALICE_UID,
          authorName: "Alice",
          mediaType: "PHOTO",
          mediaDataUrl: "data:image/jpeg;base64,STORY",
          thumbnailDataUrl: "",
          caption: "Coffee stop",
          mediaDurationSec: 0,
          expiresAtMs: Date.now() + 86400000,
        },
      ],
      createdAt: pastDate(250),
    })
  );
  await assertSucceeds(
    bobDb.collection("highlights").where("userId", "==", ALICE_UID).get()
  );
  await assertFails(
    bobDb.collection("highlights").doc("hl_1").delete()
  );
  await assertSucceeds(
    aliceDb.collection("videoPosts").doc("post_1").set({
      userId: ALICE_UID,
      authorName: "Alice",
      caption: "Weekend trail",
      mediaDataUrl: "data:video/mp4;base64,AAA",
      mediaDurationSec: 65,
      chunkCount: 0,
      likedByUids: [],
      createdAt: pastDate(200),
    })
  );
  await assertSucceeds(
    bobDb.collection("videoPosts").doc("post_1").update({
      likedByUids: [BOB_UID],
    })
  );

  // FeedPosts & comments (mirror SocialAndMediaRepository.publishFeedPost & addFeedPostComment)
  await assertSucceeds(
    aliceDb.collection("feedPosts").doc("feed_1").set({
      userId: ALICE_UID,
      authorName: "Alice",
      mediaType: "PHOTO",
      caption: "Golden hour walk",
      mediaDataUrl: "data:image/jpeg;base64,PHOTO",
      mediaUrls: [],
      chunkCount: 0,
      likedByUids: [],
      savedByUids: [],
      commentCount: 0,
      createdAt: pastDate(150),
    })
  );
  await assertSucceeds(
    bobDb.collection("feedPosts").doc("feed_1").collection("comments").doc("c_1").set({
      postId: "feed_1",
      userId: BOB_UID,
      authorName: "Bob",
      text: "Great shot!",
      likedByUids: [],
      createdAt: pastDate(100),
    })
  );
  // Direct reply to specific comment on feedPost succeeds
  await assertSucceeds(
    aliceDb.collection("feedPosts").doc("feed_1").collection("comments").doc("c_reply_1").set({
      postId: "feed_1",
      userId: ALICE_UID,
      authorName: "Alice",
      text: "Thanks Bob!",
      likedByUids: [],
      replyToCommentId: "c_1",
      replyToAuthorName: "Bob",
      replyToText: "Great shot!",
      createdAt: pastDate(80),
    })
  );
  // Direct reply to videoPost comment succeeds; invalid replyToAuthorName fails
  await assertSucceeds(
    aliceDb.collection("videoPosts").doc("post_1").collection("comments").doc("vc_reply_1").set({
      postId: "post_1",
      userId: ALICE_UID,
      authorName: "Alice",
      text: "Appreciate the feedback!",
      replyToCommentId: "vc_1",
      replyToAuthorName: "Bob",
      replyToText: "Nice trail!",
      createdAt: pastDate(70),
    })
  );
  await assertFails(
    aliceDb.collection("feedPosts").doc("feed_1").collection("comments").doc("c_bad_reply").set({
      postId: "feed_1",
      userId: ALICE_UID,
      authorName: "Alice",
      text: "Invalid reply",
      likedByUids: [],
      replyToCommentId: "",
      replyToAuthorName: "Bob",
      createdAt: pastDate(60),
    })
  );
  await assertSucceeds(
    aliceDb.collection("feedPosts").doc("feed_1").collection("comments").doc("c_1").update({
      likedByUids: [ALICE_UID],
    })
  );
  await assertSucceeds(
    bobDb.collection("feedPosts").doc("feed_1").update({
      commentCount: 1,
    })
  );
  await assertSucceeds(
    bobDb.collection("videoPosts").doc("post_1").collection("comments").doc("vc_reply_1").update({
      likedByUids: [BOB_UID],
    })
  );
  // Liking/saving a feedPost with legacy null optional fields must still succeed
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const adminDb = context.firestore();
    await adminDb.collection("feedPosts").doc("feed_legacy").set({
      userId: ALICE_UID,
      authorName: "Alice",
      authorPhoto: null,
      mediaType: "PHOTO",
      caption: "Legacy shot",
      mediaDataUrl: "https://example.com/legacy.jpg",
      likedByUids: [],
      savedByUids: [],
      commentCount: 0,
      createdAt: pastDate(120),
    });
  });
  await assertSucceeds(
    bobDb.collection("feedPosts").doc("feed_legacy").update({
      likedByUids: [BOB_UID],
    })
  );
  await assertSucceeds(
    bobDb.collection("feedPosts").doc("feed_legacy").update({
      savedByUids: [BOB_UID],
    })
  );
  await assertFails(
    bobDb.collection("feedPosts").doc("feed_1").delete()
  );
});

test("Social graph /follows enforces follower identity, self-follow denial, blocks, unfollow, remove-follower, and FOLLOWERS_ONLY visibility", async () => {
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const adminDb = context.firestore();
    const created = pastDate(20000);
    await adminDb.collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created));
    await adminDb.collection("publicProfiles").doc(BOB_UID).set(makePublicProfile(BOB_UID, created));
    await adminDb.collection("publicProfiles").doc(CHARLIE_UID).set(makePublicProfile(CHARLIE_UID, created));
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const charlieDb = testEnv.authenticatedContext(CHARLIE_UID).firestore();

  // FOLLOWERS_ONLY visibility setting succeeds on publicProfile
  await assertSucceeds(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      photosVisibility: "FOLLOWERS_ONLY",
      videosVisibility: "FOLLOWERS_ONLY",
      infoVisibility: "FOLLOWERS_ONLY",
      updatedAt: pastDate(1000),
    })
  );

  // Alice follows Bob
  const followId = `${ALICE_UID}_${BOB_UID}`;
  await assertSucceeds(
    aliceDb.collection("follows").doc(followId).set({
      followerUid: ALICE_UID,
      followingUid: BOB_UID,
      followerName: "Alice",
      createdAt: pastDate(900),
    })
  );

  // Self-follow fails
  await assertFails(
    aliceDb.collection("follows").doc(`${ALICE_UID}_${ALICE_UID}`).set({
      followerUid: ALICE_UID,
      followingUid: ALICE_UID,
      followerName: "Alice",
      createdAt: pastDate(850),
    })
  );

  // Charlie cannot spoof Alice following Charlie or delete Alice->Bob follow
  await assertFails(
    charlieDb.collection("follows").doc(`${ALICE_UID}_${CHARLIE_UID}`).set({
      followerUid: ALICE_UID,
      followingUid: CHARLIE_UID,
      createdAt: pastDate(800),
    })
  );
  await assertFails(charlieDb.collection("follows").doc(followId).delete());

  // Bob (recipient) can remove Alice as a follower
  await assertSucceeds(bobDb.collection("follows").doc(followId).delete());

  // Re-create and let Alice unfollow Bob
  await assertSucceeds(
    aliceDb.collection("follows").doc(followId).set({
      followerUid: ALICE_UID,
      followingUid: BOB_UID,
      followerName: "Alice",
      createdAt: pastDate(700),
    })
  );
  await assertSucceeds(aliceDb.collection("follows").doc(followId).delete());

  // Blocking prevents following
  await assertSucceeds(
    bobDb.collection("blocks").doc(`${BOB_UID}_${ALICE_UID}`).set({
      blockerUid: BOB_UID,
      blockedUid: ALICE_UID,
      createdAt: pastDate(600),
    })
  );
  await assertFails(
    aliceDb.collection("follows").doc(followId).set({
      followerUid: ALICE_UID,
      followingUid: BOB_UID,
      createdAt: pastDate(500),
    })
  );
});

test("Verified Firebase Storage path fields are allowed on profiles, feed posts, stories, highlights, videos, and chat messages while invalid paths fail", async () => {
  const created = pastDate(20000);
  const matchId = `${ALICE_UID}_${BOB_UID}`;
  await testEnv.withSecurityRulesDisabled(async (context) => {
    const adminDb = context.firestore();
    await adminDb.collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created));
    await adminDb.collection("publicProfiles").doc(BOB_UID).set(makePublicProfile(BOB_UID, created));
    await adminDb.collection("matches").doc(matchId).set({
      participantUids: [ALICE_UID, BOB_UID],
      createdBy: ALICE_UID,
      conversationType: "DIRECT",
      createdAt: created,
      updatedAt: created,
    });
  });

  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();

  // Valid Storage path on publicProfile
  await assertSucceeds(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      photoDataUrl: "https://firebasestorage.googleapis.com/v0/b/demo/o/photo_0.jpg?alt=media",
      photoStoragePath: `users/${ALICE_UID}/profile_photos/photo_0.jpg`,
      profilePhotos: ["https://firebasestorage.googleapis.com/v0/b/demo/o/photo_0.jpg?alt=media"],
      photoStoragePaths: [`users/${ALICE_UID}/profile_photos/photo_0.jpg`],
      updatedAt: pastDate(1000),
    })
  );

  // Invalid Storage path outside users/ fails
  await assertFails(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      photoStoragePath: "invalid_root/photo_0.jpg",
      updatedAt: pastDate(900),
    })
  );

  // Valid Storage paths on feedPost, story, highlight, showcase video, and chat message
  await assertSucceeds(
    aliceDb.collection("feedPosts").doc("feed_storage_1").set({
      userId: ALICE_UID,
      authorName: "Alice",
      mediaType: "PHOTO",
      caption: "With storage metadata",
      mediaDataUrl: "https://firebasestorage.googleapis.com/v0/b/demo/o/p1.jpg?alt=media",
      mediaStoragePath: `users/${ALICE_UID}/feed_posts/feed_storage_1_0.jpg`,
      mediaUrls: ["https://firebasestorage.googleapis.com/v0/b/demo/o/p1.jpg?alt=media"],
      mediaStoragePaths: [`users/${ALICE_UID}/feed_posts/feed_storage_1_0.jpg`],
      chunkCount: 0,
      likedByUids: [],
      savedByUids: [],
      commentCount: 0,
      createdAt: pastDate(800),
    })
  );

  await assertSucceeds(
    aliceDb.collection("stories").doc("story_storage_1").set({
      userId: ALICE_UID,
      authorName: "Alice",
      mediaType: "VIDEO",
      mediaDataUrl: "https://firebasestorage.googleapis.com/v0/b/demo/o/s1.mp4?alt=media",
      mediaStoragePath: `users/${ALICE_UID}/stories/story_storage_1.mp4`,
      thumbnailDataUrl: "https://firebasestorage.googleapis.com/v0/b/demo/o/s1.jpg?alt=media",
      thumbnailStoragePath: `users/${ALICE_UID}/stories/story_storage_1_thumb.jpg`,
      mediaDurationSec: 12,
      chunkCount: 0,
      viewerUids: [ALICE_UID],
      expiresAt: new Date(Date.now() + 86400000),
      expiresAtMs: Date.now() + 86400000,
      createdAt: pastDate(700),
    })
  );

  await assertSucceeds(
    aliceDb.collection("highlights").doc("hl_storage_1").set({
      userId: ALICE_UID,
      title: "Trips",
      coverUrl: "https://firebasestorage.googleapis.com/v0/b/demo/o/cover.jpg?alt=media",
      coverStoragePath: `users/${ALICE_UID}/highlights/hl_storage_1_cover.jpg`,
      storyItems: [],
      createdAt: pastDate(600),
    })
  );

  await assertSucceeds(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).collection("videos").doc("vid_storage_1").set({
      userId: ALICE_UID,
      caption: "Stored video",
      mediaDataUrl: "https://firebasestorage.googleapis.com/v0/b/demo/o/vid.mp4?alt=media",
      mediaStoragePath: `users/${ALICE_UID}/profile_videos/vid_storage_1.mp4`,
      thumbnailDataUrl: "https://firebasestorage.googleapis.com/v0/b/demo/o/vid_thumb.jpg?alt=media",
      thumbnailStoragePath: `users/${ALICE_UID}/profile_videos/vid_storage_1_thumb.jpg`,
      mediaDurationSec: 20,
      chunkCount: 0,
      createdAt: pastDate(500),
    })
  );

  await assertSucceeds(
    aliceDb.collection("matches").doc(matchId).collection("messages").doc("msg_storage_1").set({
      matchId,
      senderId: ALICE_UID,
      participantUids: [ALICE_UID, BOB_UID],
      text: "",
      messageType: "PHOTO",
      mediaDataUrl: "https://firebasestorage.googleapis.com/v0/b/demo/o/chat.jpg?alt=media",
      mediaStoragePath: `users/${ALICE_UID}/chat_media/${matchId}/msg_storage_1.jpg`,
      readByUids: [ALICE_UID],
      createdAt: pastDate(400),
    })
  );
});

test("Moderator can delete violating user posts and send moderation notices to the author", async () => {
  const adminUid = "admin_mod_1";
  const created = pastDate(5000);

  await testEnv.withSecurityRulesDisabled(async (ctx) => {
    const db = ctx.firestore();
    await db.collection("feedPosts").doc("violating_post_1").set({
      userId: ALICE_UID,
      authorName: "Alice",
      caption: "Offensive post caption",
      mediaType: "TEXT",
      likedByUids: [],
      savedByUids: [],
      commentCount: 0,
      createdAt: created,
    });
  });

  const modDb = testEnv.authenticatedContext(adminUid, {
    email: "davidelvisaghamomwan@gmail.com",
    email_verified: true,
  }).firestore();
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  // Non-admin Bob cannot delete Alice's post or send a moderation notice
  await assertFails(bobDb.collection("feedPosts").doc("violating_post_1").delete());
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("moderationNotices").doc("notice_unauth").set({
      targetUid: ALICE_UID,
      moderatorUid: BOB_UID,
      contentType: "POST",
      contentId: "violating_post_1",
      reason: "Spam, scam, or fraud",
      read: false,
      createdAt: pastDate(1000),
    })
  );

  // Moderator deletes Alice's post and sends a notice to Alice
  await assertSucceeds(modDb.collection("feedPosts").doc("violating_post_1").delete());
  await assertSucceeds(
    modDb.collection("users").doc(ALICE_UID).collection("moderationNotices").doc("notice_1").set({
      targetUid: ALICE_UID,
      moderatorUid: adminUid,
      contentType: "POST",
      contentId: "violating_post_1",
      contentPreview: "Offensive post caption",
      reason: "Harassment or bullying",
      details: "Removed for violating community guidelines.",
      read: false,
      createdAt: pastDate(1000),
    })
  );

  // Target user Alice can read and mark read=true; Bob cannot read Alice's notice
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("moderationNotices").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("moderationNotices").get());
  await assertSucceeds(
    aliceDb.collection("users").doc(ALICE_UID).collection("moderationNotices").doc("notice_1").update({
      read: true,
    })
  );
  // Alice cannot alter the reason field
  await assertFails(
    aliceDb.collection("users").doc(ALICE_UID).collection("moderationNotices").doc("notice_1").update({
      reason: "Tampered",
    })
  );
});

test("Dismissed activity ids are owner-only and validated", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const dismissedRef = (db, uid, activityId) =>
    db.collection("users").doc(uid).collection("dismissedActivity").doc(activityId);

  const validDismissal = (uid, activityId) => ({
    userId: uid,
    activityId,
    dismissedAt: pastDate(1000),
  });

  // Alice dismisses her own like notification; repeating it is idempotent
  await assertSucceeds(
    dismissedRef(aliceDb, ALICE_UID, "postlike_post_1_uid_b").set(
      validDismissal(ALICE_UID, "postlike_post_1_uid_b")
    )
  );
  await assertSucceeds(
    dismissedRef(aliceDb, ALICE_UID, "postlike_post_1_uid_b").set(
      validDismissal(ALICE_UID, "postlike_post_1_uid_b")
    )
  );

  // Alice can list her own dismissals, Bob cannot read or write them
  await assertSucceeds(aliceDb.collection("users").doc(ALICE_UID).collection("dismissedActivity").get());
  await assertFails(bobDb.collection("users").doc(ALICE_UID).collection("dismissedActivity").get());
  await assertFails(
    dismissedRef(bobDb, ALICE_UID, "follow_1").set(validDismissal(ALICE_UID, "follow_1"))
  );

  // Alice cannot forge another user's id or add unexpected fields
  await assertFails(
    dismissedRef(aliceDb, ALICE_UID, "follow_1").set(validDismissal(BOB_UID, "follow_1"))
  );
  await assertFails(
    dismissedRef(aliceDb, ALICE_UID, "follow_2").set({
      ...validDismissal(ALICE_UID, "follow_2"),
      read: true,
    })
  );

  // Alice can clear a dismissal, Bob cannot clear hers
  await assertSucceeds(dismissedRef(aliceDb, ALICE_UID, "postlike_post_1_uid_b").delete());
  await assertFails(dismissedRef(bobDb, ALICE_UID, "postlike_post_1_uid_b").delete());
});

test("Unique username registry prevents duplicate claims and enforces valid format", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();

  // Alice claims "alice.kindred"
  await assertSucceeds(
    aliceDb.collection("usernames").doc("alice.kindred").set({
      userId: ALICE_UID,
      username: "alice.kindred",
      updatedAt: pastDate(5000),
    })
  );

  // Bob can get to check availability, but listing /usernames is denied
  await assertSucceeds(bobDb.collection("usernames").doc("alice.kindred").get());
  await assertFails(bobDb.collection("usernames").get());

  // Bob cannot claim or overwrite "alice.kindred"
  await assertFails(
    bobDb.collection("usernames").doc("alice.kindred").set({
      userId: BOB_UID,
      username: "alice.kindred",
      updatedAt: pastDate(4000),
    })
  );
  await assertFails(bobDb.collection("usernames").doc("alice.kindred").delete());

  // Invalid username formats fail (too short, uppercase, leading dot, consecutive dots)
  for (const invalid of ["ab", "Alice1", ".alice", "alice..1"]) {
    await assertFails(
      bobDb.collection("usernames").doc(invalid).set({
        userId: BOB_UID,
        username: invalid,
        updatedAt: pastDate(3000),
      })
    );
  }

  // Bob cannot set Alice's username on his public profile even if updating bio
  const created = pastDate(10000);
  await assertSucceeds(
    bobDb.collection("publicProfiles").doc(BOB_UID).set(makePublicProfile(BOB_UID, created))
  );
  await assertFails(
    bobDb.collection("publicProfiles").doc(BOB_UID).update({
      username: "alice.kindred",
      updatedAt: pastDate(1000),
    })
  );
});

test("Public profile enforces max 3 username changes per month and blocks clearing username", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = pastDate(20000);
  const currentUtcMonth = new Date().toISOString().slice(0, 7);

  await assertSucceeds(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created))
  );

  // Initial username set from empty (0 monthly changes used)
  {
    const batch = aliceDb.batch();
    batch.set(aliceDb.collection("usernames").doc("alice_start"), {
      userId: ALICE_UID,
      username: "alice_start",
      updatedAt: pastDate(9000),
    });
    batch.update(aliceDb.collection("publicProfiles").doc(ALICE_UID), {
      username: "alice_start",
      updatedAt: pastDate(9000),
    });
    await assertSucceeds(batch.commit());
  }

  // Clearing username back to empty must FAIL
  await assertFails(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      username: "",
      updatedAt: pastDate(8500),
    })
  );

  // Changes 1, 2, and 3 in the same UTC month must SUCCEED
  const steps = [
    ["alice_start", "alice_one", 1],
    ["alice_one", "alice_two", 2],
    ["alice_two", "alice_three", 3],
  ];
  for (let i = 0; i < steps.length; i++) {
    const [prevU, nextU, nextCount] = steps[i];
    const ts = pastDate(7000 - i * 1000);
    const batch = aliceDb.batch();
    batch.set(aliceDb.collection("usernames").doc(nextU), {
      userId: ALICE_UID,
      username: nextU,
      updatedAt: ts,
    });
    batch.delete(aliceDb.collection("usernames").doc(prevU));
    batch.update(aliceDb.collection("publicProfiles").doc(ALICE_UID), {
      username: nextU,
      usernameChangeMonth: currentUtcMonth,
      usernameChangesInMonth: nextCount,
      updatedAt: ts,
    });
    await assertSucceeds(batch.commit());
  }

  // 4th username change in the same month must FAIL (with 4, 3, or tampered month)
  {
    const batch = aliceDb.batch();
    batch.set(aliceDb.collection("usernames").doc("alice_four"), {
      userId: ALICE_UID,
      username: "alice_four",
      updatedAt: pastDate(500),
    });
    batch.delete(aliceDb.collection("usernames").doc("alice_three"));
    batch.update(aliceDb.collection("publicProfiles").doc(ALICE_UID), {
      username: "alice_four",
      usernameChangeMonth: currentUtcMonth,
      usernameChangesInMonth: 4,
      updatedAt: pastDate(500),
    });
    await assertFails(batch.commit());
  }

  {
    const batch = aliceDb.batch();
    batch.set(aliceDb.collection("usernames").doc("alice_cheat"), {
      userId: ALICE_UID,
      username: "alice_cheat",
      updatedAt: pastDate(400),
    });
    batch.update(aliceDb.collection("publicProfiles").doc(ALICE_UID), {
      username: "alice_cheat",
      usernameChangeMonth: "2099-01",
      usernameChangesInMonth: 1,
      updatedAt: pastDate(400),
    });
    await assertFails(batch.commit());
  }

  // Updating bio without changing username still SUCCEEDS even after 3 changes used
  await assertSucceeds(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      bio: "Fresh bio after reaching monthly username cap.",
      updatedAt: pastDate(300),
    })
  );
});

test("A realistic full profile save succeeds and a forbidden value is still rejected", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = pastDate(10000);

  // Seed the profile the way an older build left it: an avatarSeed longer than the current
  // 40-character limit. The edit-profile save below never writes avatarSeed, so a stale value in
  // it must not reject the whole save.
  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("publicProfiles").doc(ALICE_UID).set({
      ...makePublicProfile(ALICE_UID, created),
      avatarSeed: "a".repeat(64),
    });
  });

  const savedAt = pastDate(1000);
  const fullSave = aliceDb.batch();
  fullSave.set(aliceDb.collection("usernames").doc("alice_wonder"), {
    userId: ALICE_UID,
    username: "alice_wonder",
    updatedAt: savedAt,
  });
  fullSave.update(aliceDb.collection("publicProfiles").doc(ALICE_UID), {
    displayName: "Alice Wonder",
    username: "alice_wonder",
    usernameChangesInMonth: 0,
    pronouns: "she/her",
    bio: "Coffee walks, architecture, weekend trail runs, and pottery.",
    profileLink: "https://example.com/alice",
    gender: "Non-binary",
    age: 28,
    dateOfBirth: "1998-05-04",
    interests: ["Coffee", "Hiking", "Pottery"],
    photoDataUrl:
      "https://firebasestorage.googleapis.com/v0/b/demo/o/users%2Falice_123%2Fprofile_pictures%2Fphoto_0.jpg?alt=media",
    photoStoragePath: "users/alice_123/profile_pictures/photo_0.jpg",
    profilePhotos: [
      "https://firebasestorage.googleapis.com/v0/b/demo/o/users%2Falice_123%2Fprofile_pictures%2Fphoto_0.jpg?alt=media",
    ],
    photoStoragePaths: ["users/alice_123/profile_pictures/photo_0.jpg"],
    profileCompleted: true,
    updatedAt: savedAt,
  });
  await assertSucceeds(fullSave.commit());

  // Values the rules legitimately forbid are still rejected.
  await assertFails(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      gender: "Female",
      updatedAt: pastDate(900),
    })
  );
  await assertFails(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      bio: "x".repeat(501),
      updatedAt: pastDate(800),
    })
  );
});

test("Profile verification enforces owner-only records, zero-trust Blue Tick activation, and admin approval", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const adminDb = testEnv
    .authenticatedContext("admin_uid_1", {
      email: "davidelvisaghamomwan@gmail.com",
      email_verified: true,
    })
    .firestore();
  const created = pastDate(10000);

  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created));
    await context.firestore().collection("publicProfiles").doc(BOB_UID).set(makePublicProfile(BOB_UID, created));
  });

  // Owner cannot forge isVerified = true on publicProfiles without verified phone + selfie + active payment
  await assertFails(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      isVerified: true,
      verifiedTier: "BLUE_MONTHLY",
      updatedAt: pastDate(900),
    })
  );

  // Owner cannot mark verificationStatus = 'VERIFIED' until phone + selfie + ACTIVE payment are all true
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("verifications")
      .doc("current")
      .set({
        userId: ALICE_UID,
        phoneVerified: true,
        selfieCaptured: false,
        paymentStatus: "NONE",
        verificationStatus: "VERIFIED",
        updatedAt: pastDate(800),
      })
  );

  // Step 1 & 2: Owner saves verified phone + live selfie with IN_PROGRESS status
  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("verifications")
      .doc("current")
      .set({
        userId: ALICE_UID,
        phoneNumberMasked: "+1 ••••• 0199",
        phoneVerified: true,
        phoneVerifiedAt: pastDate(700),
        selfieDataUrl: "https://example.com/selfie.jpg",
        selfieStoragePath: `users/${ALICE_UID}/verification/selfie_1.jpg`,
        selfieCaptured: true,
        selfieCapturedAt: pastDate(650),
        paymentStatus: "NONE",
        verificationStatus: "IN_PROGRESS",
        updatedAt: pastDate(600),
      })
  );

  // Bob cannot read or overwrite Alice's private verification record
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("verifications").doc("current").get()
  );
  await assertFails(
    bobDb.collection("users").doc(ALICE_UID).collection("verifications").doc("current").delete()
  );

  // Step 3: A paid submission can claim ACTIVE payment, but a normal user cannot mark it VERIFIED.
  const activateTs = pastDate(500);
  const paidSubmission = {
    userId: ALICE_UID,
    phoneNumberMasked: "+1 ••••• 0199",
    phoneVerified: true,
    phoneVerifiedAt: pastDate(700),
    selfieDataUrl: "https://example.com/selfie.jpg",
    selfieStoragePath: `users/${ALICE_UID}/verification/selfie_1.jpg`,
    selfieCaptured: true,
    selfieCapturedAt: pastDate(650),
    planId: "quarterly_blue",
    planTitle: "Quarterly Plus",
    planPriceDisplay: "$24.99 / 3 mo",
    billingProductId: "kindred_verified_quarterly",
    billingPurchaseToken: "tok_play_12345",
    billingOrderId: "GPA.1234-5678",
    paymentStatus: "ACTIVE",
    verificationStatus: "IN_PROGRESS",
    paidUntilMs: Date.now() + 86400000,
    updatedAt: activateTs,
  };

  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("verifications")
      .doc("current")
      .set({ ...paidSubmission, verificationStatus: "VERIFIED" })
  );

  await assertSucceeds(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("verifications")
      .doc("current")
      .set(paidSubmission)
  );

  // Even with a plausible purchase token and ACTIVE payment, the badge itself stays admin-only.
  await assertFails(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      isVerified: true,
      verifiedTier: "BLUE_QUARTERLY",
      updatedAt: activateTs,
    })
  );

  // Admin approval activates the badge and verification record.
  const approvalBatch = adminDb.batch();
  approvalBatch.update(
    adminDb.collection("users").doc(ALICE_UID).collection("verifications").doc("current"),
    {
      verificationStatus: "VERIFIED",
      paymentStatus: "ACTIVE",
      updatedAt: pastDate(400),
    }
  );
  approvalBatch.update(adminDb.collection("publicProfiles").doc(ALICE_UID), {
    isVerified: true,
    verifiedTier: "BLUE_QUARTERLY",
    updatedAt: pastDate(400),
  });
  await assertSucceeds(approvalBatch.commit());

  // Admin can list verification records and revoke/approve another user's Blue Tick
  await assertSucceeds(adminDb.collectionGroup("verifications").get());
  await assertSucceeds(
    adminDb.collection("publicProfiles").doc(ALICE_UID).update({
      isVerified: false,
      verifiedTier: "",
      updatedAt: pastDate(300),
    })
  );
  await assertSucceeds(
    adminDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("verifications")
      .doc("current")
      .update({
        verificationStatus: "REVOKED",
        paymentStatus: "EXPIRED",
        updatedAt: pastDate(300),
      })
  );
});

test("Admin email fallback requires a verified email and admin-doc access still works", async () => {
  const unverifiedAdminDb = testEnv
    .authenticatedContext("admin_uid_unverified", {
      email: "davidelvisaghamomwan@gmail.com",
      email_verified: false,
    })
    .firestore();

  await assertFails(unverifiedAdminDb.collection("reports").get());
  await assertFails(unverifiedAdminDb.collectionGroup("verifications").get());

  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("admins").doc("admin_uid_doc").set({ role: "admin" });
  });
  const adminDocDb = testEnv.authenticatedContext("admin_uid_doc").firestore();
  await assertSucceeds(adminDocDb.collection("reports").get());
});

 test("Admin can approve and revoke another user's Blue Tick across profile, verification, and GeoCells", async () => {
  const adminDb = testEnv
    .authenticatedContext("admin_uid_1", {
      email: "davidelvisaghamomwan@gmail.com",
      email_verified: true,
    })
    .firestore();
  const created = pastDate(10000);
  const cellRef = adminDb.collection("geoCells").doc("9q8y").collection("profiles").doc(ALICE_UID);
  const profileRef = adminDb.collection("publicProfiles").doc(ALICE_UID);
  const verificationRef = adminDb
    .collection("users")
    .doc(ALICE_UID)
    .collection("verifications")
    .doc("current");

  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await db.collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created));
    await db.collection("geoCells").doc("9q8y").collection("profiles").doc(ALICE_UID).set(
      makeGeoCellProfile(ALICE_UID, "9q8y", created)
    );
    await db.collection("users").doc(ALICE_UID).collection("verifications").doc("current").set({
      userId: ALICE_UID,
      phoneVerified: true,
      phoneVerifiedAt: pastDate(900),
      selfieCaptured: true,
      selfieCapturedAt: pastDate(850),
      billingPurchaseToken: "tok_play_pending_12345",
      paymentStatus: "ACTIVE",
      verificationStatus: "IN_PROGRESS",
      updatedAt: pastDate(800),
    });
  });

  // Approval: the same three documents the app updates in one batch.
  const approveTs = pastDate(500);
  const approve = adminDb.batch();
  approve.update(verificationRef, {
    verificationStatus: "VERIFIED",
    paymentStatus: "ACTIVE",
    updatedAt: approveTs,
  });
  approve.update(profileRef, {
    isVerified: true,
    verifiedTier: "BLUE_MONTHLY",
    updatedAt: approveTs,
  });
  approve.update(cellRef, {
    isVerified: true,
    verifiedTier: "BLUE_MONTHLY",
    updatedAt: approveTs,
  });
  await assertSucceeds(approve.commit());

  const approvedCell = await cellRef.get();
  if (approvedCell.data().isVerified !== true || approvedCell.data().verifiedTier !== "BLUE_MONTHLY") {
    throw new Error("Admin approval did not mirror the badge onto GeoCells");
  }

  // Revocation: remove the badge from all three documents.
  const revokeTs = pastDate(300);
  const revoke = adminDb.batch();
  revoke.update(verificationRef, {
    verificationStatus: "REVOKED",
    paymentStatus: "EXPIRED",
    updatedAt: revokeTs,
  });
  revoke.update(profileRef, {
    isVerified: false,
    verifiedTier: "",
    updatedAt: revokeTs,
  });
  revoke.update(cellRef, {
    isVerified: false,
    verifiedTier: "",
    updatedAt: revokeTs,
  });
  await assertSucceeds(revoke.commit());

  const revokedCell = await cellRef.get();
  if (revokedCell.data().isVerified !== false || revokedCell.data().verifiedTier !== "") {
    throw new Error("Admin revocation did not clear the GeoCell badge");
  }
});

test("Admin moderator-verification flow still works while non-admins cannot use it", async () => {
  const adminUid = "admin_uid_1";
  const adminDb = testEnv.authenticatedContext(adminUid, {
    email: "davidelvisaghamomwan@gmail.com",
    email_verified: true,
  }).firestore();
  const created = pastDate(10000);

  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("publicProfiles").doc(adminUid).set(makePublicProfile(adminUid, created));
  });

  const verifyTs = pastDate(500);
  const batch = adminDb.batch();
  batch.set(
    adminDb.collection("users").doc(adminUid).collection("verifications").doc("current"),
    {
      userId: adminUid,
      phoneNumberMasked: "+1 ••••• 0199",
      phoneVerified: true,
      phoneVerifiedAt: pastDate(700),
      selfieDataUrl: "https://example.com/selfie.jpg",
      selfieCaptured: true,
      selfieCapturedAt: pastDate(650),
      billingPurchaseToken: "MODERATOR_AUTO_VERIFIED",
      paymentStatus: "MODERATOR_VERIFIED",
      verificationStatus: "VERIFIED",
      updatedAt: verifyTs,
    }
  );
  batch.update(adminDb.collection("publicProfiles").doc(adminUid), {
    isVerified: true,
    verifiedTier: "MODERATOR_VERIFIED",
    updatedAt: verifyTs,
  });
  await assertSucceeds(batch.commit());

  // The same owner-tier write from a non-admin is still rejected.
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  await assertFails(
    bobDb.collection("users").doc(BOB_UID).collection("verifications").doc("current").set({
      userId: BOB_UID,
      phoneVerified: true,
      selfieCaptured: true,
      billingPurchaseToken: "tok_self_granted",
      paymentStatus: "MODERATOR_VERIFIED",
      verificationStatus: "VERIFIED",
      updatedAt: pastDate(400),
    })
  );
});

test("Verification badges cannot be forged through geoCells or self-assigned moderator tier", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const adminDb = testEnv
    .authenticatedContext("admin_uid_1", {
      email: "davidelvisaghamomwan@gmail.com",
      email_verified: true,
    })
    .firestore();
  const created = pastDate(10000);

  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created));
    await context.firestore().collection("geoCells").doc("9q8y").collection("profiles").doc(ALICE_UID).set(makeGeoCellProfile(ALICE_UID, "9q8y", created));
  });

  await assertFails(
    aliceDb
      .collection("geoCells")
      .doc("9q8y")
      .collection("profiles")
      .doc(ALICE_UID)
      .update({
        isVerified: true,
        verifiedTier: "BLUE_MONTHLY",
        updatedAt: pastDate(900),
      })
  );

  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("verifications")
      .doc("current")
      .set({
        userId: ALICE_UID,
        phoneVerified: true,
        selfieCaptured: true,
        billingPurchaseToken: "tok_self_granted",
        paymentStatus: "MODERATOR_VERIFIED",
        verificationStatus: "VERIFIED",
        updatedAt: pastDate(800),
      })
  );

  // A fabricated ACTIVE payment token still cannot mark the record VERIFIED.
  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("verifications")
      .doc("current")
      .set({
        userId: ALICE_UID,
        phoneVerified: true,
        selfieCaptured: true,
        billingPurchaseToken: "fake_play_token_12345",
        paymentStatus: "ACTIVE",
        verificationStatus: "VERIFIED",
        updatedAt: pastDate(800),
      })
  );

  await assertFails(
    aliceDb
      .collection("users")
      .doc(ALICE_UID)
      .collection("verifications")
      .doc("current")
      .set({
        userId: ALICE_UID,
        phoneVerified: true,
        selfieCaptured: true,
        paymentStatus: "ACTIVE",
        verificationStatus: "VERIFIED",
        updatedAt: pastDate(800),
      })
  );

  await assertSucceeds(
    adminDb.collection("publicProfiles").doc(ALICE_UID).update({
      isVerified: true,
      verifiedTier: "BLUE_MONTHLY",
      updatedAt: pastDate(400),
    })
  );

  await assertSucceeds(
    aliceDb
      .collection("geoCells")
      .doc("9q8y")
      .collection("profiles")
      .doc(ALICE_UID)
      .update({
        isVerified: true,
        verifiedTier: "BLUE_MONTHLY",
        updatedAt: pastDate(300),
      })
  );
});

test("Profile video visibility, followers, blocks, and media chunks are enforced server-side", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const adminDb = testEnv
    .authenticatedContext("admin_uid_1", {
      email: "davidelvisaghamomwan@gmail.com",
      email_verified: true,
    })
    .firestore();
  const created = pastDate(10000);

  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await db.collection("publicProfiles").doc(ALICE_UID).set({
      ...makePublicProfile(ALICE_UID, created),
      videosVisibility: "FOLLOWERS_ONLY",
    });
    await db.collection("publicProfiles").doc(ALICE_UID).collection("videos").doc("video_1").set({
      userId: ALICE_UID,
      caption: "Private showcase",
      mediaDurationSec: 12,
      chunkCount: 1,
      mediaStoragePath: `users/${ALICE_UID}/profile_videos/video_1.mp4`,
      createdAt: created,
    });
    await db
      .collection("publicProfiles")
      .doc(ALICE_UID)
      .collection("videos")
      .doc("video_1")
      .collection("mediaChunks")
      .doc("chunk_0")
      .set({
        ownerUid: ALICE_UID,
        seq: 0,
        dataBase64: "AAAA",
        createdAt: created,
      });
  });

  const videoRef = (db) =>
    db.collection("publicProfiles").doc(ALICE_UID).collection("videos").doc("video_1");
  const chunkRef = (db) => videoRef(db).collection("mediaChunks").doc("chunk_0");

  // A one-sided friendship cannot be minted to bypass FRIENDS_ONLY/MATCHES_AND_FRIENDS access.
  await assertFails(
    bobDb.collection("friendships").doc(`${ALICE_UID}_${BOB_UID}`).set({
      participantUids: [ALICE_UID, BOB_UID],
      createdBy: BOB_UID,
      createdAt: pastDate(950),
    })
  );

  // Non-follower cannot read the video, list the collection, or fetch its media chunk.
  await assertFails(videoRef(bobDb).get());
  await assertFails(bobDb.collection("publicProfiles").doc(ALICE_UID).collection("videos").get());
  await assertFails(chunkRef(bobDb).get());

  // Following Alice grants follower-only access.
  await assertSucceeds(
    bobDb.collection("follows").doc(`${BOB_UID}_${ALICE_UID}`).set({
      followerUid: BOB_UID,
      followingUid: ALICE_UID,
      createdAt: pastDate(900),
    })
  );
  await assertSucceeds(videoRef(bobDb).get());
  await assertSucceeds(bobDb.collection("publicProfiles").doc(ALICE_UID).collection("videos").get());
  await assertSucceeds(chunkRef(bobDb).get());

  // Owner and admin always retain access.
  await assertSucceeds(videoRef(aliceDb).get());
  await assertSucceeds(videoRef(adminDb).get());

  // Blocking revokes the blocked viewer's access immediately, even though the follow row remains.
  await assertSucceeds(
    aliceDb.collection("blocks").doc(`${ALICE_UID}_${BOB_UID}`).set({
      blockerUid: ALICE_UID,
      blockedUid: BOB_UID,
      createdAt: pastDate(800),
    })
  );
  await assertFails(videoRef(bobDb).get());
  await assertFails(chunkRef(bobDb).get());
});

test("Profile picture updates via publicProfiles and geoCells batch commit succeed", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = pastDate(10000);

  await testEnv.withSecurityRulesDisabled(async (context) => {
    await context.firestore().collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created));
    await context.firestore().collection("geoCells").doc("9q8y").collection("profiles").doc(ALICE_UID).set(makeGeoCellProfile(ALICE_UID, "9q8y", created));
    await context.firestore().collection("geoCells").doc("9q8").collection("profiles").doc(ALICE_UID).set(makeGeoCellProfile(ALICE_UID, "9q8", created));
  });

  const uploadTs = pastDate(500);
  const photoUrl = "https://kindred-media-api.davidelvisaghamomwan.workers.dev/media/public/users/alice_123/profile_pictures/profile_1712345678.jpg";
  const storagePath = "users/alice_123/profile_pictures/profile_1712345678.jpg";

  const batch = aliceDb.batch();
  batch.update(aliceDb.collection("publicProfiles").doc(ALICE_UID), {
    photoDataUrl: photoUrl,
    photoStoragePath: storagePath,
    profilePhotos: [photoUrl],
    photoStoragePaths: [storagePath],
    updatedAt: uploadTs,
  });
  batch.set(
    aliceDb.collection("geoCells").doc("9q8y").collection("profiles").doc(ALICE_UID),
    {
      ...makeGeoCellProfile(ALICE_UID, "9q8y", created),
      photoDataUrl: photoUrl,
      photoStoragePath: storagePath,
      profilePhotos: [photoUrl],
      photoStoragePaths: [storagePath],
      updatedAt: uploadTs,
    }
  );
  batch.set(
    aliceDb.collection("geoCells").doc("9q8").collection("profiles").doc(ALICE_UID),
    {
      ...makeGeoCellProfile(ALICE_UID, "9q8", created),
      photoDataUrl: photoUrl,
      photoStoragePath: storagePath,
      profilePhotos: [photoUrl],
      photoStoragePaths: [storagePath],
      updatedAt: uploadTs,
    }
  );

  await assertSucceeds(batch.commit());
});

test("Global Test Community protects isTestAccount spoofing, blocks test verification, and restricts automation collections to admin reads", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const bobDb = testEnv.authenticatedContext(BOB_UID).firestore();
  const adminDb = testEnv.authenticatedContext("admin_123", { email: "davidelvisaghamomwan@gmail.com", email_verified: true }).firestore();
  const created = pastDate(10000);

  await testEnv.withSecurityRulesDisabled(async (context) => {
    const db = context.firestore();
    await db.collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created));
    await db.collection("publicProfiles").doc("tc_global_01").set({
      ...makePublicProfile("tc_global_01", created),
      displayName: "Camila",
      isTestAccount: true,
      testCommunityId: "global_test_community_v1",
      isVerified: false,
      verifiedTier: "",
    });
    await db.collection("testCommunities").doc("global_test_community_v1").set({
      communityId: "global_test_community_v1",
      status: "ACTIVE",
      totalGeneratedAccounts: 50,
    });
    await db.collection("testCommunityAccounts").doc("tc_global_01").set({
      uid: "tc_global_01",
      testCommunityId: "global_test_community_v1",
      isTestAccount: true,
    });
  });

  // Ordinary client cannot self-assign isTestAccount on profile create or update
  await assertFails(
    bobDb.collection("publicProfiles").doc(BOB_UID).set({
      ...makePublicProfile(BOB_UID, created),
      isTestAccount: true,
      testCommunityId: "global_test_community_v1",
    })
  );
  await assertFails(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      isTestAccount: true,
      updatedAt: pastDate(500),
    })
  );

  // Neither test owner nor admin client can set isVerified = true on a test account
  const testDb = testEnv.authenticatedContext("tc_global_01").firestore();
  await assertFails(
    testDb.collection("verifications").doc("tc_global_01").set({
      userId: "tc_global_01",
      phoneVerified: true,
      selfieCaptured: true,
      paymentStatus: "NONE",
      verificationStatus: "DRAFT",
      updatedAt: pastDate(400),
    })
  );
  await assertFails(
    adminDb.collection("publicProfiles").doc("tc_global_01").update({
      isVerified: true,
      verifiedTier: "BLUE_MONTHLY",
      updatedAt: pastDate(300),
    })
  );

  // Test Community backend collections deny regular users, allow admin reads, and deny client writes
  await assertFails(aliceDb.collection("testCommunities").doc("global_test_community_v1").get());
  await assertFails(aliceDb.collection("testCommunityAccounts").doc("tc_global_01").get());
  await assertSucceeds(adminDb.collection("testCommunities").doc("global_test_community_v1").get());
  await assertSucceeds(adminDb.collection("testCommunityAccounts").doc("tc_global_01").get());
  await assertFails(
    adminDb.collection("testCommunities").doc("global_test_community_v1").set({
      communityId: "global_test_community_v1",
      status: "STOPPED",
    })
  );
});

test("Location tag fields (cityLabel, country, authorCity, authorCountry) are rejected on profiles, posts, reels, and stories", async () => {
  const aliceDb = testEnv.authenticatedContext(ALICE_UID).firestore();
  const created = pastDate(5000);

  await assertFails(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).set({
      ...makePublicProfile(ALICE_UID, created),
      cityLabel: "San Francisco",
    })
  );
  await assertFails(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).set({
      ...makePublicProfile(ALICE_UID, created),
      country: "United States",
    })
  );
  await assertSucceeds(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).set(makePublicProfile(ALICE_UID, created))
  );

  await assertFails(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      cityLabel: "New York",
      updatedAt: pastDate(1000),
    })
  );
  await assertFails(
    aliceDb.collection("publicProfiles").doc(ALICE_UID).update({
      country: "Canada",
      updatedAt: pastDate(1000),
    })
  );

  await assertFails(
    aliceDb.collection("feedPosts").doc("fp_loc_1").set({
      userId: ALICE_UID,
      authorName: "Alice",
      authorCity: "Paris",
      authorCountry: "France",
      caption: "Morning coffee",
      mediaType: "TEXT",
      createdAt: created,
    })
  );
  await assertFails(
    aliceDb.collection("videoPosts").doc("vp_loc_1").set({
      userId: ALICE_UID,
      authorName: "Alice",
      authorCountry: "France",
      caption: "Reel",
      mediaDurationSec: 5,
      chunkCount: 0,
      createdAt: created,
    })
  );
  await assertFails(
    aliceDb.collection("stories").doc("st_loc_1").set({
      userId: ALICE_UID,
      authorName: "Alice",
      authorCountry: "France",
      mediaType: "PHOTO",
      expiresAtMs: Date.now() + 60000,
      createdAt: created,
    })
  );
});




