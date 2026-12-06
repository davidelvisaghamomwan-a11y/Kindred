-- Kindred social-data migration 0001
-- Schema only: applying this file creates empty tables. It does not import or delete Firestore data.
-- JSON payloads preserve model fields during the staged cutover; indexed columns enforce identity and access paths.
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS users (
  uid TEXT PRIMARY KEY, email TEXT, payload TEXT NOT NULL DEFAULT '{}',
  created_at TEXT, updated_at TEXT
);
CREATE TABLE IF NOT EXISTS public_profiles (
  uid TEXT PRIMARY KEY REFERENCES users(uid) ON DELETE CASCADE,
  username TEXT, discoverable INTEGER NOT NULL DEFAULT 1,
  suspended INTEGER NOT NULL DEFAULT 0, photos_visibility TEXT NOT NULL DEFAULT 'EVERYONE',
  videos_visibility TEXT NOT NULL DEFAULT 'EVERYONE', info_visibility TEXT NOT NULL DEFAULT 'EVERYONE',
  geohash TEXT, geohash3 TEXT, geohash4 TEXT, test_community_id TEXT,
  payload TEXT NOT NULL DEFAULT '{}', created_at TEXT, updated_at TEXT
);
CREATE UNIQUE INDEX IF NOT EXISTS idx_public_profiles_username ON public_profiles(username) WHERE username IS NOT NULL AND username <> '';
CREATE INDEX IF NOT EXISTS idx_public_profiles_discovery ON public_profiles(discoverable,suspended,geohash3,geohash4);
CREATE INDEX IF NOT EXISTS idx_public_profiles_test_community ON public_profiles(test_community_id);
CREATE TABLE IF NOT EXISTS private_users (
  uid TEXT PRIMARY KEY REFERENCES users(uid) ON DELETE CASCADE,
  payload TEXT NOT NULL DEFAULT '{}', created_at TEXT, updated_at TEXT
);
CREATE TABLE IF NOT EXISTS usernames (
  username TEXT PRIMARY KEY COLLATE NOCASE, uid TEXT NOT NULL REFERENCES users(uid) ON DELETE CASCADE,
  created_at TEXT
);
CREATE TABLE IF NOT EXISTS presence (
  uid TEXT PRIMARY KEY REFERENCES users(uid) ON DELETE CASCADE,
  online INTEGER NOT NULL DEFAULT 0, hide_online_status INTEGER NOT NULL DEFAULT 0,
  last_seen_at TEXT, updated_at TEXT
);

CREATE TABLE IF NOT EXISTS follows (
  follower_uid TEXT NOT NULL REFERENCES users(uid) ON DELETE CASCADE,
  following_uid TEXT NOT NULL REFERENCES users(uid) ON DELETE CASCADE,
  payload TEXT NOT NULL DEFAULT '{}', created_at TEXT,
  PRIMARY KEY(follower_uid,following_uid), CHECK(follower_uid <> following_uid)
);
CREATE INDEX IF NOT EXISTS idx_follows_following ON follows(following_uid,follower_uid);
CREATE TABLE IF NOT EXISTS friend_requests (
  id TEXT PRIMARY KEY, from_uid TEXT NOT NULL REFERENCES users(uid), to_uid TEXT NOT NULL REFERENCES users(uid),
  status TEXT NOT NULL DEFAULT 'PENDING', payload TEXT NOT NULL DEFAULT '{}', created_at TEXT, updated_at TEXT
);
CREATE INDEX IF NOT EXISTS idx_friend_requests_inbox ON friend_requests(to_uid,status,created_at);
CREATE INDEX IF NOT EXISTS idx_friend_requests_outbox ON friend_requests(from_uid,status,created_at);
CREATE TABLE IF NOT EXISTS friendships (
  id TEXT PRIMARY KEY, user_a TEXT NOT NULL REFERENCES users(uid), user_b TEXT NOT NULL REFERENCES users(uid),
  payload TEXT NOT NULL DEFAULT '{}', created_at TEXT, CHECK(user_a < user_b), UNIQUE(user_a,user_b)
);
CREATE TABLE IF NOT EXISTS blocks (
  blocker_uid TEXT NOT NULL REFERENCES users(uid), blocked_uid TEXT NOT NULL REFERENCES users(uid),
  reason TEXT, created_at TEXT, PRIMARY KEY(blocker_uid,blocked_uid), CHECK(blocker_uid <> blocked_uid)
);
CREATE INDEX IF NOT EXISTS idx_blocks_blocked ON blocks(blocked_uid,blocker_uid);
CREATE TABLE IF NOT EXISTS swipes (
  from_uid TEXT NOT NULL REFERENCES users(uid), to_uid TEXT NOT NULL REFERENCES users(uid),
  direction TEXT NOT NULL, created_at TEXT, payload TEXT NOT NULL DEFAULT '{}',
  PRIMARY KEY(from_uid,to_uid)
);
CREATE TABLE IF NOT EXISTS profile_likes (
  from_uid TEXT NOT NULL REFERENCES users(uid), to_uid TEXT NOT NULL REFERENCES users(uid),
  created_at TEXT, PRIMARY KEY(from_uid,to_uid)
);
CREATE INDEX IF NOT EXISTS idx_profile_likes_target ON profile_likes(to_uid,created_at);
CREATE TABLE IF NOT EXISTS profile_views (
  id TEXT PRIMARY KEY, viewer_uid TEXT NOT NULL REFERENCES users(uid), target_uid TEXT NOT NULL REFERENCES users(uid),
  viewed_at TEXT, payload TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_profile_views_target ON profile_views(target_uid,viewed_at);
CREATE TABLE IF NOT EXISTS favorites (
  user_uid TEXT NOT NULL REFERENCES users(uid), target_uid TEXT NOT NULL REFERENCES users(uid),
  payload TEXT NOT NULL DEFAULT '{}', created_at TEXT, PRIMARY KEY(user_uid,target_uid)
);

CREATE TABLE IF NOT EXISTS posts (
  id TEXT PRIMARY KEY, author_uid TEXT NOT NULL REFERENCES users(uid),
  media_type TEXT, visibility TEXT NOT NULL DEFAULT 'PUBLIC',
  test_community_id TEXT, created_at TEXT, updated_at TEXT,
  payload TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_posts_feed ON posts(visibility,created_at DESC);
CREATE INDEX IF NOT EXISTS idx_posts_author ON posts(author_uid,created_at DESC);
CREATE INDEX IF NOT EXISTS idx_posts_test_community ON posts(test_community_id,created_at DESC);
CREATE TABLE IF NOT EXISTS post_likes (
  post_id TEXT NOT NULL REFERENCES posts(id) ON DELETE CASCADE, user_uid TEXT NOT NULL REFERENCES users(uid),
  created_at TEXT, PRIMARY KEY(post_id,user_uid)
);
CREATE INDEX IF NOT EXISTS idx_post_likes_user ON post_likes(user_uid,created_at DESC);
CREATE TABLE IF NOT EXISTS post_saves (
  post_id TEXT NOT NULL REFERENCES posts(id) ON DELETE CASCADE, user_uid TEXT NOT NULL REFERENCES users(uid),
  created_at TEXT, PRIMARY KEY(post_id,user_uid)
);
CREATE TABLE IF NOT EXISTS comments (
  id TEXT PRIMARY KEY, post_id TEXT NOT NULL REFERENCES posts(id) ON DELETE CASCADE,
  author_uid TEXT NOT NULL REFERENCES users(uid), parent_comment_id TEXT REFERENCES comments(id),
  created_at TEXT, payload TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_comments_post ON comments(post_id,created_at);
CREATE TABLE IF NOT EXISTS comment_likes (
  comment_id TEXT NOT NULL REFERENCES comments(id) ON DELETE CASCADE,
  user_uid TEXT NOT NULL REFERENCES users(uid), created_at TEXT, PRIMARY KEY(comment_id,user_uid)
);
CREATE TABLE IF NOT EXISTS stories (
  id TEXT PRIMARY KEY, author_uid TEXT NOT NULL REFERENCES users(uid),
  media_type TEXT, expires_at TEXT, expires_at_ms INTEGER, test_community_id TEXT,
  created_at TEXT, payload TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_stories_author_expiry ON stories(author_uid,expires_at,created_at DESC);
CREATE INDEX IF NOT EXISTS idx_stories_expiry ON stories(expires_at);
CREATE TABLE IF NOT EXISTS story_views (
  story_id TEXT NOT NULL REFERENCES stories(id) ON DELETE CASCADE,
  viewer_uid TEXT NOT NULL REFERENCES users(uid), viewed_at TEXT, PRIMARY KEY(story_id,viewer_uid)
);
CREATE TABLE IF NOT EXISTS story_likes (
  story_id TEXT NOT NULL REFERENCES stories(id) ON DELETE CASCADE,
  user_uid TEXT NOT NULL REFERENCES users(uid), created_at TEXT, PRIMARY KEY(story_id,user_uid)
);
CREATE TABLE IF NOT EXISTS story_highlights (
  id TEXT PRIMARY KEY, owner_uid TEXT NOT NULL REFERENCES users(uid),
  title TEXT, cover_storage_path TEXT, payload TEXT NOT NULL DEFAULT '{}', created_at TEXT
);
CREATE TABLE IF NOT EXISTS profile_videos (
  id TEXT PRIMARY KEY, owner_uid TEXT NOT NULL REFERENCES users(uid),
  media_storage_path TEXT, thumbnail_storage_path TEXT, created_at TEXT, payload TEXT NOT NULL DEFAULT '{}'
);

CREATE TABLE IF NOT EXISTS matches (
  id TEXT PRIMARY KEY, conversation_type TEXT NOT NULL DEFAULT 'MATCH',
  last_message_at TEXT, created_at TEXT, updated_at TEXT, payload TEXT NOT NULL DEFAULT '{}'
);
CREATE TABLE IF NOT EXISTS match_participants (
  match_id TEXT NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
  user_uid TEXT NOT NULL REFERENCES users(uid), joined_at TEXT, PRIMARY KEY(match_id,user_uid)
);
CREATE INDEX IF NOT EXISTS idx_match_participants_user ON match_participants(user_uid,match_id);
CREATE TABLE IF NOT EXISTS messages (
  id TEXT PRIMARY KEY, match_id TEXT NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
  sender_uid TEXT NOT NULL REFERENCES users(uid), message_type TEXT,
  created_at TEXT, expires_at_ms INTEGER, payload TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_messages_match_created ON messages(match_id,created_at DESC);
CREATE INDEX IF NOT EXISTS idx_messages_expiry ON messages(expires_at_ms);
CREATE TABLE IF NOT EXISTS message_participants (
  message_id TEXT NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
  user_uid TEXT NOT NULL REFERENCES users(uid), PRIMARY KEY(message_id,user_uid)
);
CREATE TABLE IF NOT EXISTS message_reads (
  message_id TEXT NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
  user_uid TEXT NOT NULL REFERENCES users(uid), read_at TEXT, PRIMARY KEY(message_id,user_uid)
);
CREATE TABLE IF NOT EXISTS message_deletions (
  message_id TEXT NOT NULL REFERENCES messages(id) ON DELETE CASCADE,
  user_uid TEXT NOT NULL REFERENCES users(uid), deleted_at TEXT, PRIMARY KEY(message_id,user_uid)
);
CREATE TABLE IF NOT EXISTS typing_status (
  match_id TEXT NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
  user_uid TEXT NOT NULL REFERENCES users(uid), is_typing INTEGER NOT NULL DEFAULT 0, updated_at TEXT,
  PRIMARY KEY(match_id,user_uid)
);
CREATE TABLE IF NOT EXISTS calls (
  id TEXT PRIMARY KEY, match_id TEXT NOT NULL REFERENCES matches(id) ON DELETE CASCADE,
  caller_uid TEXT NOT NULL REFERENCES users(uid), callee_uid TEXT NOT NULL REFERENCES users(uid),
  status TEXT, created_at TEXT, updated_at TEXT, payload TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_calls_match_created ON calls(match_id,created_at DESC);
CREATE TABLE IF NOT EXISTS call_participants (
  call_id TEXT NOT NULL REFERENCES calls(id) ON DELETE CASCADE,
  user_uid TEXT NOT NULL REFERENCES users(uid), PRIMARY KEY(call_id,user_uid)
);

CREATE TABLE IF NOT EXISTS geo_profiles (
  uid TEXT PRIMARY KEY REFERENCES users(uid) ON DELETE CASCADE,
  geohash TEXT, geohash3 TEXT, geohash4 TEXT, coarse_latitude REAL, coarse_longitude REAL,
  updated_at TEXT
);
CREATE INDEX IF NOT EXISTS idx_geo_profiles_cells ON geo_profiles(geohash3,geohash4);
CREATE TABLE IF NOT EXISTS reports (
  id TEXT PRIMARY KEY, reporter_uid TEXT NOT NULL REFERENCES users(uid),
  reported_uid TEXT REFERENCES users(uid), status TEXT NOT NULL DEFAULT 'OPEN',
  created_at TEXT, payload TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_reports_status_created ON reports(status,created_at DESC);
CREATE TABLE IF NOT EXISTS moderation_notices (
  id TEXT PRIMARY KEY, target_uid TEXT NOT NULL REFERENCES users(uid),
  moderator_uid TEXT REFERENCES users(uid), is_read INTEGER NOT NULL DEFAULT 0,
  created_at TEXT, payload TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_moderation_notices_target ON moderation_notices(target_uid,is_read,created_at DESC);
CREATE TABLE IF NOT EXISTS admin_activity_log (
  id TEXT PRIMARY KEY, actor_uid TEXT, target_uid TEXT, created_at TEXT, payload TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_admin_activity_created ON admin_activity_log(created_at DESC);
CREATE TABLE IF NOT EXISTS admins (uid TEXT PRIMARY KEY REFERENCES users(uid), payload TEXT NOT NULL DEFAULT '{}');
CREATE TABLE IF NOT EXISTS moderators (uid TEXT PRIMARY KEY REFERENCES users(uid), payload TEXT NOT NULL DEFAULT '{}');
CREATE TABLE IF NOT EXISTS notifications (
  id TEXT PRIMARY KEY, recipient_uid TEXT NOT NULL REFERENCES users(uid),
  type TEXT, is_read INTEGER NOT NULL DEFAULT 0, created_at TEXT, payload TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_notifications_recipient ON notifications(recipient_uid,is_read,created_at DESC);
CREATE TABLE IF NOT EXISTS fcm_tokens (
  id TEXT PRIMARY KEY, user_uid TEXT NOT NULL REFERENCES users(uid), token TEXT NOT NULL UNIQUE,
  platform TEXT, updated_at TEXT
);
CREATE INDEX IF NOT EXISTS idx_fcm_tokens_user ON fcm_tokens(user_uid);
CREATE TABLE IF NOT EXISTS verifications (
  id TEXT PRIMARY KEY, user_uid TEXT NOT NULL REFERENCES users(uid),
  status TEXT, updated_at TEXT, payload TEXT NOT NULL DEFAULT '{}'
);
CREATE INDEX IF NOT EXISTS idx_verifications_user ON verifications(user_uid,updated_at DESC);
CREATE TABLE IF NOT EXISTS test_communities (
  id TEXT PRIMARY KEY, status TEXT, payload TEXT NOT NULL DEFAULT '{}', created_at TEXT, updated_at TEXT
);
CREATE TABLE IF NOT EXISTS test_community_members (
  community_id TEXT NOT NULL REFERENCES test_communities(id) ON DELETE CASCADE,
  user_uid TEXT NOT NULL REFERENCES users(uid) ON DELETE CASCADE,
  created_at TEXT, PRIMARY KEY(community_id,user_uid)
);

-- Deliberately no media blob/base64 columns: media bytes remain in R2.
-- Call streaming chunks must be redesigned as bounded transient transport, not persisted in D1.
