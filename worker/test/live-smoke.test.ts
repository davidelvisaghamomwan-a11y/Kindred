import assert from "node:assert/strict";
import test from "node:test";

const liveBaseUrl = process.env.KINDRED_LIVE_WORKER_URL?.trim().replace(/\/+$/, "");

test(
  "Live GET /health returns Kindred media API status and bindings",
  { skip: !liveBaseUrl },
  async () => {
    const healthRes = await fetch(`${liveBaseUrl}/health`);
    const healthText = await healthRes.text();
    console.log("LIVE /health status:", healthRes.status, "body:", healthText);
    assert.equal(healthRes.status, 200, `Expected HTTP 200 from /health, got ${healthRes.status}: ${healthText}`);
    const health = JSON.parse(healthText) as Record<string, unknown>;
    assert.equal(health.ok, true);
    assert.equal(health.service, "kindred-media-api");
    assert.equal(health.publicBucketBound, true, "KINDRED_PUBLIC R2 binding missing on live Worker");
    assert.equal(health.cloudinaryConfigured, true, "Cloudinary env/secrets missing on live Worker");
    assert.equal(health.signingConfigured, true, "MEDIA_SIGNING_SECRET missing on live Worker");
    assert.equal(health.d1Bound, true, "D1 binding missing on live Worker");
  }
);

test(
  "Live D1 social routes are deployed and require authentication (401, not 404)",
  { skip: !liveBaseUrl },
  async () => {
    const postsRes = await fetch(`${liveBaseUrl}/api/v1/posts?limit=1&offset=0`);
    const postsText = await postsRes.text();
    console.log("LIVE /api/v1/posts (no auth) status:", postsRes.status, "body:", postsText);
    assert.notEqual(
      postsRes.status,
      404,
      "GET /api/v1/posts returned 404; the D1 social Worker build is not deployed. Redeploy the Worker before shipping the app."
    );
    assert.equal(postsRes.status, 401);
  }
);

test(
  "Live POST /media/upload rejects unauthenticated and invalid Firebase JWT requests with 401",
  { skip: !liveBaseUrl },
  async () => {
    const uploadUnauthRes = await fetch(`${liveBaseUrl}/media/upload`, {
      method: "POST",
      headers: {
        "X-Object-Key": "profile_pictures/probe/test.jpg",
        "Content-Type": "image/jpeg",
      },
      body: new Uint8Array([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x01, 0xff, 0xd9]),
    });
    const uploadUnauthText = await uploadUnauthRes.text();
    console.log("LIVE /media/upload (no auth) status:", uploadUnauthRes.status, "body:", uploadUnauthText);
    assert.equal(uploadUnauthRes.status, 401);

    const uploadBadTokenRes = await fetch(`${liveBaseUrl}/media/upload`, {
      method: "POST",
      headers: {
        Authorization: "Bearer invalid.jwt.token",
        "X-Object-Key": "profile_pictures/probe/test.jpg",
        "Content-Type": "image/jpeg",
      },
      body: new Uint8Array([0xff, 0xd8, 0xff, 0xe0, 0x00, 0x01, 0xff, 0xd9]),
    });
    const uploadBadTokenText = await uploadBadTokenRes.text();
    console.log("LIVE /media/upload (bad token) status:", uploadBadTokenRes.status, "body:", uploadBadTokenText);
    assert.equal(uploadBadTokenRes.status, 401);
  }
);

test(
  "Live POST /media/sign-url and DELETE /media/object reject unauthenticated requests with 401",
  { skip: !liveBaseUrl },
  async () => {
    const signUrlUnauthRes = await fetch(`${liveBaseUrl}/media/sign-url`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ objectKey: "users/probe/chat_media/m1/test.jpg" }),
    });
    const signUrlUnauthText = await signUrlUnauthRes.text();
    console.log("LIVE /media/sign-url (no auth) status:", signUrlUnauthRes.status, "body:", signUrlUnauthText);
    assert.equal(signUrlUnauthRes.status, 401);

    const deleteUnauthRes = await fetch(`${liveBaseUrl}/media/object?key=profile_pictures/probe/test.jpg`, {
      method: "DELETE",
    });
    const deleteUnauthText = await deleteUnauthRes.text();
    console.log("LIVE /media/object (no auth) status:", deleteUnauthRes.status, "body:", deleteUnauthText);
    assert.equal(deleteUnauthRes.status, 401);
  }
);

test(
  "Live GET /media/public and /media/private enforce delivery and isolation guards",
  { skip: !liveBaseUrl },
  async () => {
    const publicMissingRes = await fetch(
      `${liveBaseUrl}/media/public/users/probe/feed_posts/nonexistent_smoke_probe.jpg`
    );
    const publicMissingText = await publicMissingRes.text();
    console.log("LIVE /media/public (missing object) status:", publicMissingRes.status, "body:", publicMissingText);
    assert.equal(publicMissingRes.status, 404);

    const publicPrivateLeakRes = await fetch(
      `${liveBaseUrl}/media/public/users/probe/chat_media/m1/nonexistent_smoke_probe.jpg`
    );
    const publicPrivateLeakText = await publicPrivateLeakRes.text();
    console.log(
      "LIVE /media/public (private category block) status:",
      publicPrivateLeakRes.status,
      "body:",
      publicPrivateLeakText
    );
    assert.equal(publicPrivateLeakRes.status, 403);

    const privateUnauthRes = await fetch(
      `${liveBaseUrl}/media/private/users/probe/chat_media/m1/nonexistent_smoke_probe.jpg`
    );
    const privateUnauthText = await privateUnauthRes.text();
    console.log("LIVE /media/private (no auth) status:", privateUnauthRes.status, "body:", privateUnauthText);
    assert.equal(privateUnauthRes.status, 401);
  }
);

test(
  "Live /admin/test-community/* routes are deployed and require admin authentication (401, not 404)",
  { skip: !liveBaseUrl },
  async () => {
    const overviewRes = await fetch(`${liveBaseUrl}/admin/test-community/overview`);
    const overviewText = await overviewRes.text();
    console.log("LIVE /admin/test-community/overview (no auth) status:", overviewRes.status, "body:", overviewText);
    assert.notEqual(
      overviewRes.status,
      404,
      "GET /admin/test-community/overview returned 404; Test Community Worker routes are not deployed."
    );
    assert.equal(overviewRes.status, 401);

    const generateRes = await fetch(`${liveBaseUrl}/admin/test-community/generate`, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: "{}",
    });
    const generateText = await generateRes.text();
    console.log("LIVE /admin/test-community/generate (no auth) status:", generateRes.status, "body:", generateText);
    assert.equal(generateRes.status, 401);
  }
);

