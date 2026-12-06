import assert from "node:assert/strict";
import test from "node:test";
import { isValidD1HighlightStoryKey } from "../src/d1Highlights.ts";

test("highlight story media references must belong to the owner's R2 stories folder", () => {
  assert.equal(isValidD1HighlightStoryKey("u1","users/u1/stories/story.jpg"),true);
  assert.equal(isValidD1HighlightStoryKey("u1","users/u2/stories/story.jpg"),false);
  assert.equal(isValidD1HighlightStoryKey("u1","users/u1/feed_posts/post.jpg"),false);
  assert.equal(isValidD1HighlightStoryKey("u1","data:image/jpeg;base64,AAAA"),false);
  assert.equal(isValidD1HighlightStoryKey("u1","users/u1/stories/../secret.jpg"),false);
});
