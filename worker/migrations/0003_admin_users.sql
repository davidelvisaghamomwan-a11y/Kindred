-- Kindred — D1 admin/moderator grants
-- Replaces the retired Firestore admins/{uid} lookup. Rows are matched by uid
-- (the old document id) or by email (case-insensitive). Access still requires a
-- verified Firebase email, enforced by the Worker.
--
-- To keep a moderator who previously had a Firestore admins/{uid} document:
--   INSERT INTO admin_users (uid, email, role, created_at_ms, updated_at_ms)
--   VALUES ('<firebase-uid>', '<verified-email-or-empty>', 'MODERATOR', <ms>, <ms>)
--   ON CONFLICT(uid) DO UPDATE SET role = excluded.role, email = excluded.email,
--     updated_at_ms = excluded.updated_at_ms;
--
-- role must be ADMIN or MODERATOR. ADMIN_EMAILS continues to grant owner/admin
-- access as a configuration-level allowance.

CREATE TABLE IF NOT EXISTS admin_users (
  uid TEXT PRIMARY KEY NOT NULL,
  email TEXT NOT NULL DEFAULT '' COLLATE NOCASE,
  role TEXT NOT NULL DEFAULT 'MODERATOR',
  created_at_ms INTEGER NOT NULL,
  updated_at_ms INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_admin_users_email ON admin_users (email);
