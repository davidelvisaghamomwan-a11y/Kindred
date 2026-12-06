-- Kindred Social App — Cloudflare D1 Initial Schema Migration
-- Covers all 24 social, messaging, discovery, stories, moderation, verification, coins/gifting, and settings domains.
-- Safe and idempotent (CREATE TABLE IF NOT EXISTS / CREATE INDEX IF NOT EXISTS).

PRAGMA foreign_keys = ON;

-- 1. User Profiles & Account Preferences & Usernames
CREATE TABLE IF NOT EXISTS profiles (
  user_id TEXT PRIMARY KEY,
  display_name TEXT NOT NULL DEFAULT '',
  username TEXT NOT NULL DEFAULT '',
  pronouns TEXT NOT NULL DEFAULT '',
  bio TEXT NOT NULL DEFAULT '',
  profile_link TEXT NOT NULL DEFAULT '',
  date_of_birth TEXT NOT NULL DEFAULT '',
  age INTEGER NOT NULL DEFAULT 18,
  gender TEXT NOT NULL DEFAULT '',
  interested_in TEXT NOT NULL DEFAULT 'Everyone',
  looking_for TEXT NOT NULL DEFAULT 'Long-term partner',
  interests_json TEXT NOT NULL DEFAULT '[]',
  profile_photos_json TEXT NOT NULL DEFAULT '[]',
  photo_storage_paths_json TEXT NOT NULL DEFAULT '[]',
  geohash TEXT NOT NULL DEFAULT '',
  geohash_cell TEXT NOT NULL DEFAULT '',
  account_privacy TEXT NOT NULL DEFAULT 'PUBLIC',
  photos_visibility TEXT NOT NULL DEFAULT 'PUBLIC',
  videos_visibility TEXT NOT NULL DEFAULT 'PUBLIC',
  info_visibility TEXT NOT NULL DEFAULT 'PUBLIC',
  hide_online_status INTEGER NOT NULL DEFAULT 0,
  discoverable INTEGER NOT NULL DEFAULT 1,
  profile_completed INTEGER NOT NULL DEFAULT 0,
  suspended INTEGER NOT NULL DEFAULT 0,
  is_verified INTEGER NOT NULL DEFAULT 0,
  verified_tier TEXT NOT NULL DEFAULT '',
  verified_at_ms INTEGER,
  followers_count INTEGER NOT NULL DEFAULT 0,
  following_count INTEGER NOT NULL DEFAULT 0,
  account_type TEXT NOT NULL DEFAULT 'GENUINE',
  test_community_id TEXT NOT NULL DEFAULT '',
  updated_at_ms INTEGER NOT NULL DEFAULT 0,
  created_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_profiles_username ON profiles(username);
CREATE INDEX IF NOT EXISTS idx_profiles_geohash_cell ON profiles(geohash_cell);
CREATE INDEX IF NOT EXISTS idx_profiles_discoverable ON profiles(discoverable, suspended, updated_at_ms DESC);

CREATE TABLE IF NOT EXISTS usernames (
  username_lower TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  updated_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_usernames_user_id ON usernames(user_id);

CREATE TABLE IF NOT EXISTS user_preferences (
  user_id TEXT PRIMARY KEY,
  email TEXT NOT NULL DEFAULT '',
  min_age INTEGER NOT NULL DEFAULT 18,
  max_age INTEGER NOT NULL DEFAULT 55,
  max_distance_km INTEGER NOT NULL DEFAULT 50,
  latitude REAL NOT NULL DEFAULT 0,
  longitude REAL NOT NULL DEFAULT 0,
  updated_at_ms INTEGER NOT NULL DEFAULT 0
);

-- 2. Follow & Unfollow
CREATE TABLE IF NOT EXISTS follows (
  id TEXT PRIMARY KEY,
  follower_uid TEXT NOT NULL,
  following_uid TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(follower_uid, following_uid)
);

CREATE INDEX IF NOT EXISTS idx_follows_follower ON follows(follower_uid, created_at_ms DESC);
CREATE INDEX IF NOT EXISTS idx_follows_following ON follows(following_uid, created_at_ms DESC);

-- 3. Friend Requests & Friendships
CREATE TABLE IF NOT EXISTS friend_requests (
  id TEXT PRIMARY KEY,
  from_uid TEXT NOT NULL,
  to_uid TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'PENDING', -- PENDING | ACCEPTED | DECLINED | CANCELLED
  message TEXT NOT NULL DEFAULT '',
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  updated_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(from_uid, to_uid)
);

CREATE INDEX IF NOT EXISTS idx_friend_requests_to ON friend_requests(to_uid, status, updated_at_ms DESC);
CREATE INDEX IF NOT EXISTS idx_friend_requests_from ON friend_requests(from_uid, status, updated_at_ms DESC);

CREATE TABLE IF NOT EXISTS friendships (
  id TEXT PRIMARY KEY,
  user_a TEXT NOT NULL,
  user_b TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(user_a, user_b)
);

CREATE INDEX IF NOT EXISTS idx_friendships_a ON friendships(user_a);
CREATE INDEX IF NOT EXISTS idx_friendships_b ON friendships(user_b);

-- 4. Blocking, Favorites, Profile Likes & Profile Views
CREATE TABLE IF NOT EXISTS blocks (
  id TEXT PRIMARY KEY,
  blocker_uid TEXT NOT NULL,
  blocked_uid TEXT NOT NULL,
  blocked_display_name TEXT NOT NULL DEFAULT '',
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(blocker_uid, blocked_uid)
);

CREATE INDEX IF NOT EXISTS idx_blocks_blocker ON blocks(blocker_uid, created_at_ms DESC);
CREATE INDEX IF NOT EXISTS idx_blocks_blocked ON blocks(blocked_uid);

CREATE TABLE IF NOT EXISTS favorites (
  id TEXT PRIMARY KEY,
  owner_uid TEXT NOT NULL,
  target_uid TEXT NOT NULL,
  target_display_name TEXT NOT NULL DEFAULT '',
  target_photo_url TEXT NOT NULL DEFAULT '',
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(owner_uid, target_uid)
);

CREATE INDEX IF NOT EXISTS idx_favorites_owner ON favorites(owner_uid, created_at_ms DESC);

CREATE TABLE IF NOT EXISTS profile_likes (
  id TEXT PRIMARY KEY,
  from_uid TEXT NOT NULL,
  to_uid TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(from_uid, to_uid)
);

CREATE INDEX IF NOT EXISTS idx_profile_likes_to ON profile_likes(to_uid, created_at_ms DESC);
CREATE INDEX IF NOT EXISTS idx_profile_likes_from ON profile_likes(from_uid, created_at_ms DESC);

CREATE TABLE IF NOT EXISTS profile_views (
  id TEXT PRIMARY KEY,
  viewer_uid TEXT NOT NULL,
  viewed_uid TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_profile_views_viewed ON profile_views(viewed_uid, created_at_ms DESC);
CREATE INDEX IF NOT EXISTS idx_profile_views_pair ON profile_views(viewer_uid, viewed_uid, created_at_ms DESC);

-- 5. Matching, Discovery & Swipes
CREATE TABLE IF NOT EXISTS swipes (
  id TEXT PRIMARY KEY,
  from_uid TEXT NOT NULL,
  to_uid TEXT NOT NULL,
  liked INTEGER NOT NULL DEFAULT 0,
  super_like INTEGER NOT NULL DEFAULT 0,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(from_uid, to_uid)
);

CREATE INDEX IF NOT EXISTS idx_swipes_from ON swipes(from_uid, created_at_ms DESC);
CREATE INDEX IF NOT EXISTS idx_swipes_to ON swipes(to_uid, liked);

-- 6. Feed Posts
CREATE TABLE IF NOT EXISTS feed_posts (
  id TEXT PRIMARY KEY,
  post_id TEXT NOT NULL,
  user_id TEXT NOT NULL,
  author_name TEXT NOT NULL DEFAULT '',
  author_username TEXT NOT NULL DEFAULT '',
  author_photo_url TEXT NOT NULL DEFAULT '',
  author_verified INTEGER NOT NULL DEFAULT 0,
  caption TEXT NOT NULL DEFAULT '',
  media_type TEXT NOT NULL DEFAULT 'PHOTO', -- PHOTO | VIDEO | CAROUSEL
  media_url TEXT NOT NULL DEFAULT '',
  thumbnail_url TEXT NOT NULL DEFAULT '',
  media_urls_json TEXT NOT NULL DEFAULT '[]',
  media_storage_path TEXT NOT NULL DEFAULT '',
  media_storage_paths_json TEXT NOT NULL DEFAULT '[]',
  duration_ms INTEGER NOT NULL DEFAULT 0,
  like_count INTEGER NOT NULL DEFAULT 0,
  comment_count INTEGER NOT NULL DEFAULT 0,
  save_count INTEGER NOT NULL DEFAULT 0,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  updated_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_feed_posts_created ON feed_posts(created_at_ms DESC);
CREATE INDEX IF NOT EXISTS idx_feed_posts_user ON feed_posts(user_id, created_at_ms DESC);

-- 7. Reels & Profile Showcase Videos
CREATE TABLE IF NOT EXISTS video_reels (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  author_name TEXT NOT NULL DEFAULT '',
  author_username TEXT NOT NULL DEFAULT '',
  author_photo_url TEXT NOT NULL DEFAULT '',
  author_verified INTEGER NOT NULL DEFAULT 0,
  caption TEXT NOT NULL DEFAULT '',
  video_url TEXT NOT NULL DEFAULT '',
  video_storage_path TEXT NOT NULL DEFAULT '',
  thumbnail_url TEXT NOT NULL DEFAULT '',
  duration_ms INTEGER NOT NULL DEFAULT 0,
  like_count INTEGER NOT NULL DEFAULT 0,
  comment_count INTEGER NOT NULL DEFAULT 0,
  save_count INTEGER NOT NULL DEFAULT 0,
  view_count INTEGER NOT NULL DEFAULT 0,
  is_sponsored INTEGER NOT NULL DEFAULT 0,
  sponsor_name TEXT NOT NULL DEFAULT '',
  sponsor_cta_label TEXT NOT NULL DEFAULT '',
  sponsor_cta_url TEXT NOT NULL DEFAULT '',
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  updated_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_video_reels_created ON video_reels(created_at_ms DESC);
CREATE INDEX IF NOT EXISTS idx_video_reels_user ON video_reels(user_id, created_at_ms DESC);

CREATE TABLE IF NOT EXISTS profile_videos (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  caption TEXT NOT NULL DEFAULT '',
  video_url TEXT NOT NULL DEFAULT '',
  video_storage_path TEXT NOT NULL DEFAULT '',
  thumbnail_url TEXT NOT NULL DEFAULT '',
  duration_ms INTEGER NOT NULL DEFAULT 0,
  created_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_profile_videos_user ON profile_videos(user_id, created_at_ms DESC);

-- 8 & 9. Likes, Saves & Comments (Posts, Reels, Comment Likes)
CREATE TABLE IF NOT EXISTS content_likes (
  id TEXT PRIMARY KEY,
  target_type TEXT NOT NULL, -- POST | REEL
  target_id TEXT NOT NULL,
  user_id TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(target_type, target_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_content_likes_target ON content_likes(target_type, target_id);
CREATE INDEX IF NOT EXISTS idx_content_likes_user ON content_likes(user_id, target_type);

CREATE TABLE IF NOT EXISTS content_saves (
  id TEXT PRIMARY KEY,
  target_type TEXT NOT NULL, -- POST | REEL
  target_id TEXT NOT NULL,
  user_id TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(target_type, target_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_content_saves_target ON content_saves(target_type, target_id);
CREATE INDEX IF NOT EXISTS idx_content_saves_user ON content_saves(user_id, target_type, created_at_ms DESC);

CREATE TABLE IF NOT EXISTS comments (
  id TEXT PRIMARY KEY,
  target_type TEXT NOT NULL, -- POST | REEL
  target_id TEXT NOT NULL,
  user_id TEXT NOT NULL,
  author_name TEXT NOT NULL DEFAULT '',
  author_username TEXT NOT NULL DEFAULT '',
  author_photo_url TEXT NOT NULL DEFAULT '',
  author_verified INTEGER NOT NULL DEFAULT 0,
  text TEXT NOT NULL DEFAULT '',
  reply_to_comment_id TEXT NOT NULL DEFAULT '',
  reply_to_author_name TEXT NOT NULL DEFAULT '',
  like_count INTEGER NOT NULL DEFAULT 0,
  created_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_comments_target ON comments(target_type, target_id, created_at_ms ASC);
CREATE INDEX IF NOT EXISTS idx_comments_user ON comments(user_id);

CREATE TABLE IF NOT EXISTS comment_likes (
  id TEXT PRIMARY KEY,
  comment_id TEXT NOT NULL,
  user_id TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(comment_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_comment_likes_comment ON comment_likes(comment_id);

-- 10, 11, 12, 13. Stories, Viewers, Likes, Comments, and Story Highlights
CREATE TABLE IF NOT EXISTS stories (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  author_name TEXT NOT NULL DEFAULT '',
  author_photo_url TEXT NOT NULL DEFAULT '',
  author_verified INTEGER NOT NULL DEFAULT 0,
  media_type TEXT NOT NULL DEFAULT 'PHOTO', -- PHOTO | VIDEO
  media_url TEXT NOT NULL DEFAULT '',
  media_storage_path TEXT NOT NULL DEFAULT '',
  thumbnail_url TEXT NOT NULL DEFAULT '',
  caption TEXT NOT NULL DEFAULT '',
  stickers_json TEXT NOT NULL DEFAULT '[]',
  duration_ms INTEGER NOT NULL DEFAULT 0,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  expires_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_stories_expires ON stories(expires_at_ms ASC);
CREATE INDEX IF NOT EXISTS idx_stories_user ON stories(user_id, created_at_ms DESC);

CREATE TABLE IF NOT EXISTS story_views (
  id TEXT PRIMARY KEY,
  story_id TEXT NOT NULL,
  viewer_uid TEXT NOT NULL,
  viewed_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(story_id, viewer_uid)
);

CREATE INDEX IF NOT EXISTS idx_story_views_story ON story_views(story_id, viewed_at_ms DESC);

CREATE TABLE IF NOT EXISTS story_likes (
  id TEXT PRIMARY KEY,
  story_id TEXT NOT NULL,
  user_id TEXT NOT NULL,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(story_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_story_likes_story ON story_likes(story_id);

CREATE TABLE IF NOT EXISTS story_comments (
  id TEXT PRIMARY KEY,
  story_id TEXT NOT NULL,
  user_id TEXT NOT NULL,
  author_name TEXT NOT NULL DEFAULT '',
  author_photo_url TEXT NOT NULL DEFAULT '',
  text TEXT NOT NULL DEFAULT '',
  created_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_story_comments_story ON story_comments(story_id, created_at_ms ASC);

CREATE TABLE IF NOT EXISTS story_highlights (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  title TEXT NOT NULL DEFAULT '',
  cover_url TEXT NOT NULL DEFAULT '',
  cover_storage_path TEXT NOT NULL DEFAULT '',
  items_json TEXT NOT NULL DEFAULT '[]',
  created_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_story_highlights_user ON story_highlights(user_id, created_at_ms DESC);

-- 14, 15, 16, 17. Conversations (Private Direct, Match & Group), Messages, Read Receipts, Typing, Presence
CREATE TABLE IF NOT EXISTS matches (
  match_id TEXT PRIMARY KEY,
  conversation_type TEXT NOT NULL DEFAULT 'MATCH', -- MATCH | DIRECT | GROUP
  title TEXT NOT NULL DEFAULT '',
  avatar_url TEXT NOT NULL DEFAULT '',
  creator_uid TEXT NOT NULL DEFAULT '',
  user_ids_json TEXT NOT NULL DEFAULT '[]',
  participant_names_json TEXT NOT NULL DEFAULT '{}',
  participant_photos_json TEXT NOT NULL DEFAULT '{}',
  last_message_id TEXT NOT NULL DEFAULT '',
  last_message_text TEXT NOT NULL DEFAULT '',
  last_message_sender_id TEXT NOT NULL DEFAULT '',
  last_message_at_ms INTEGER NOT NULL DEFAULT 0,
  last_message_read_by_json TEXT NOT NULL DEFAULT '[]',
  disappearing_ttl_seconds INTEGER NOT NULL DEFAULT 0,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  updated_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_matches_updated ON matches(updated_at_ms DESC);

CREATE TABLE IF NOT EXISTS conversation_members (
  match_id TEXT NOT NULL,
  user_id TEXT NOT NULL,
  role TEXT NOT NULL DEFAULT 'MEMBER', -- ADMIN | MEMBER
  joined_at_ms INTEGER NOT NULL DEFAULT 0,
  last_read_at_ms INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (match_id, user_id)
);

CREATE INDEX IF NOT EXISTS idx_conversation_members_user ON conversation_members(user_id, match_id);

CREATE TABLE IF NOT EXISTS messages (
  message_id TEXT PRIMARY KEY,
  match_id TEXT NOT NULL,
  sender_id TEXT NOT NULL,
  text TEXT NOT NULL DEFAULT '',
  message_type TEXT NOT NULL DEFAULT 'TEXT', -- TEXT | IMAGE | VIDEO | VOICE | GIF | CALL | STORY_REPLY | GIFT
  media_url TEXT NOT NULL DEFAULT '',
  media_storage_path TEXT NOT NULL DEFAULT '',
  thumbnail_url TEXT NOT NULL DEFAULT '',
  thumbnail_storage_path TEXT NOT NULL DEFAULT '',
  media_mime_type TEXT NOT NULL DEFAULT '',
  media_byte_size INTEGER NOT NULL DEFAULT 0,
  media_gif_id TEXT NOT NULL DEFAULT '',
  media_duration_sec INTEGER NOT NULL DEFAULT 0,
  view_once INTEGER NOT NULL DEFAULT 0,
  opened_by_recipient INTEGER NOT NULL DEFAULT 0,
  delivered_to_json TEXT NOT NULL DEFAULT '[]',
  read_by_json TEXT NOT NULL DEFAULT '[]',
  read_at_ms INTEGER,
  reply_to_message_id TEXT NOT NULL DEFAULT '',
  reply_to_sender_id TEXT NOT NULL DEFAULT '',
  reply_to_text TEXT NOT NULL DEFAULT '',
  reply_to_type TEXT NOT NULL DEFAULT '',
  story_id TEXT NOT NULL DEFAULT '',
  story_author_uid TEXT NOT NULL DEFAULT '',
  story_preview_url TEXT NOT NULL DEFAULT '',
  story_preview_caption TEXT NOT NULL DEFAULT '',
  disappearing_seconds INTEGER NOT NULL DEFAULT 0,
  expires_at_ms INTEGER,
  unsent INTEGER NOT NULL DEFAULT 0,
  unsent_at_ms INTEGER,
  deleted_for_json TEXT NOT NULL DEFAULT '[]',
  created_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_messages_match_created ON messages(match_id, created_at_ms DESC);
CREATE INDEX IF NOT EXISTS idx_messages_sender ON messages(sender_id);

CREATE TABLE IF NOT EXISTS typing_states (
  match_id TEXT NOT NULL,
  user_id TEXT NOT NULL,
  is_typing INTEGER NOT NULL DEFAULT 0,
  updated_at_ms INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (match_id, user_id)
);

CREATE TABLE IF NOT EXISTS presence (
  user_id TEXT PRIMARY KEY,
  online INTEGER NOT NULL DEFAULT 0,
  hide_online_status INTEGER NOT NULL DEFAULT 0,
  last_seen_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_presence_online ON presence(online, last_seen_ms DESC);

-- 18. Call Records & Signaling Metadata
CREATE TABLE IF NOT EXISTS call_records (
  call_id TEXT PRIMARY KEY,
  match_id TEXT NOT NULL,
  caller_id TEXT NOT NULL,
  callee_id TEXT NOT NULL,
  participant_uids_json TEXT NOT NULL DEFAULT '[]',
  caller_name TEXT NOT NULL DEFAULT '',
  callee_name TEXT NOT NULL DEFAULT '',
  call_type TEXT NOT NULL DEFAULT 'VIDEO', -- VOICE | VIDEO
  status TEXT NOT NULL DEFAULT 'RINGING', -- RINGING | CONNECTED | ENDED | MISSED | REJECTED
  caller_muted INTEGER NOT NULL DEFAULT 0,
  callee_muted INTEGER NOT NULL DEFAULT 0,
  caller_camera_on INTEGER NOT NULL DEFAULT 1,
  callee_camera_on INTEGER NOT NULL DEFAULT 1,
  duration_sec INTEGER NOT NULL DEFAULT 0,
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  answered_at_ms INTEGER,
  ended_at_ms INTEGER,
  updated_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_call_records_match ON call_records(match_id, created_at_ms DESC);
CREATE INDEX IF NOT EXISTS idx_call_records_callee ON call_records(callee_id, status, updated_at_ms DESC);

CREATE TABLE IF NOT EXISTS call_media_chunks (
  id TEXT PRIMARY KEY,
  match_id TEXT NOT NULL,
  call_id TEXT NOT NULL,
  sender_id TEXT NOT NULL,
  chunk_kind TEXT NOT NULL, -- AUDIO | VIDEO_FRAME
  sequence INTEGER NOT NULL DEFAULT 0,
  payload_url TEXT NOT NULL DEFAULT '',
  storage_path TEXT NOT NULL DEFAULT '',
  sample_rate_hz INTEGER NOT NULL DEFAULT 16000,
  created_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_call_chunks_call ON call_media_chunks(call_id, chunk_kind, sequence DESC);

-- 19 & 20. Notifications, Dismissed Activity, Reports, Moderation Notices, Admin Logs
CREATE TABLE IF NOT EXISTS notifications (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  actor_uid TEXT NOT NULL DEFAULT '',
  actor_name TEXT NOT NULL DEFAULT '',
  actor_photo_url TEXT NOT NULL DEFAULT '',
  notification_type TEXT NOT NULL,
  target_id TEXT NOT NULL DEFAULT '',
  title TEXT NOT NULL DEFAULT '',
  body TEXT NOT NULL DEFAULT '',
  is_read INTEGER NOT NULL DEFAULT 0,
  created_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_notifications_user ON notifications(user_id, created_at_ms DESC);

CREATE TABLE IF NOT EXISTS dismissed_activities (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  activity_id TEXT NOT NULL,
  dismissed_at_ms INTEGER NOT NULL DEFAULT 0,
  UNIQUE(user_id, activity_id)
);

CREATE INDEX IF NOT EXISTS idx_dismissed_activities_user ON dismissed_activities(user_id);

CREATE TABLE IF NOT EXISTS reports (
  id TEXT PRIMARY KEY,
  reporter_uid TEXT NOT NULL,
  reported_uid TEXT NOT NULL,
  reported_display_name TEXT NOT NULL DEFAULT '',
  reason TEXT NOT NULL DEFAULT '',
  details TEXT NOT NULL DEFAULT '',
  source_surface TEXT NOT NULL DEFAULT 'CHAT',
  status TEXT NOT NULL DEFAULT 'OPEN', -- OPEN | REVIEWED | ACTION_TAKEN | DISMISSED
  created_at_ms INTEGER NOT NULL DEFAULT 0,
  updated_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_reports_status ON reports(status, created_at_ms DESC);

CREATE TABLE IF NOT EXISTS moderation_notices (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  content_type TEXT NOT NULL DEFAULT 'POST',
  content_id TEXT NOT NULL DEFAULT '',
  content_preview TEXT NOT NULL DEFAULT '',
  reason TEXT NOT NULL DEFAULT '',
  details TEXT NOT NULL DEFAULT '',
  moderator_uid TEXT NOT NULL DEFAULT '',
  is_read INTEGER NOT NULL DEFAULT 0,
  created_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_moderation_notices_user ON moderation_notices(user_id, created_at_ms DESC);

CREATE TABLE IF NOT EXISTS admin_activity_log (
  id TEXT PRIMARY KEY,
  admin_uid TEXT NOT NULL,
  admin_email TEXT NOT NULL DEFAULT '',
  action TEXT NOT NULL,
  target_uid TEXT NOT NULL DEFAULT '',
  target_name TEXT NOT NULL DEFAULT '',
  content_type TEXT NOT NULL DEFAULT '',
  content_id TEXT NOT NULL DEFAULT '',
  reason TEXT NOT NULL DEFAULT '',
  details TEXT NOT NULL DEFAULT '',
  created_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_admin_log_created ON admin_activity_log(created_at_ms DESC);

-- 21. Verification Records (Phone + Live Selfie + Admin Review; no external payment tokens required)
CREATE TABLE IF NOT EXISTS verification_records (
  user_id TEXT PRIMARY KEY,
  phone_number_masked TEXT NOT NULL DEFAULT '',
  phone_verified INTEGER NOT NULL DEFAULT 0,
  selfie_captured INTEGER NOT NULL DEFAULT 0,
  selfie_url TEXT NOT NULL DEFAULT '',
  selfie_storage_path TEXT NOT NULL DEFAULT '',
  plan_id TEXT NOT NULL DEFAULT '',
  plan_title TEXT NOT NULL DEFAULT '',
  verified_tier TEXT NOT NULL DEFAULT '',
  verification_status TEXT NOT NULL DEFAULT 'NOT_STARTED', -- NOT_STARTED | IN_PROGRESS | VERIFIED | REJECTED
  review_notes TEXT NOT NULL DEFAULT '',
  submitted_at_ms INTEGER,
  verified_at_ms INTEGER,
  updated_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_verification_status ON verification_records(verification_status, updated_at_ms DESC);

-- 22. Device Tokens
CREATE TABLE IF NOT EXISTS device_tokens (
  token TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  platform TEXT NOT NULL DEFAULT 'ANDROID',
  updated_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_device_tokens_user ON device_tokens(user_id);

-- 23. Coins & Gifting Records (Pure D1 ledger; no unapproved external payment/payout integration)
CREATE TABLE IF NOT EXISTS coin_wallets (
  user_id TEXT PRIMARY KEY,
  balance INTEGER NOT NULL DEFAULT 0,
  total_earned INTEGER NOT NULL DEFAULT 0,
  total_spent INTEGER NOT NULL DEFAULT 0,
  updated_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE TABLE IF NOT EXISTS coin_transactions (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  amount INTEGER NOT NULL,
  transaction_type TEXT NOT NULL, -- BONUS | GIFT_SENT | GIFT_RECEIVED | ADMIN_ADJUSTMENT
  reference_id TEXT NOT NULL DEFAULT '',
  note TEXT NOT NULL DEFAULT '',
  created_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_coin_tx_user ON coin_transactions(user_id, created_at_ms DESC);

CREATE TABLE IF NOT EXISTS gifts (
  id TEXT PRIMARY KEY,
  sender_uid TEXT NOT NULL,
  recipient_uid TEXT NOT NULL,
  gift_code TEXT NOT NULL,
  gift_name TEXT NOT NULL DEFAULT '',
  coin_cost INTEGER NOT NULL DEFAULT 0,
  context_type TEXT NOT NULL DEFAULT 'PROFILE', -- PROFILE | CHAT | POST | REEL | STORY
  context_id TEXT NOT NULL DEFAULT '',
  message TEXT NOT NULL DEFAULT '',
  created_at_ms INTEGER NOT NULL DEFAULT 0
);

CREATE INDEX IF NOT EXISTS idx_gifts_recipient ON gifts(recipient_uid, created_at_ms DESC);
CREATE INDEX IF NOT EXISTS idx_gifts_sender ON gifts(sender_uid, created_at_ms DESC);

-- 24. App Settings
CREATE TABLE IF NOT EXISTS app_settings (
  user_id TEXT PRIMARY KEY,
  settings_json TEXT NOT NULL DEFAULT '{}',
  updated_at_ms INTEGER NOT NULL DEFAULT 0
);
