-- Kindred — Test Community admin storage in Cloudflare D1
-- Stores fictional seeded accounts, generated activity, logs, media registry and
-- deletion jobs used by the admin-only Test Community tooling. No Firebase
-- Firestore collection is used for this data.

CREATE TABLE IF NOT EXISTS test_community_documents (
  path TEXT PRIMARY KEY NOT NULL,
  doc_id TEXT NOT NULL,
  collection TEXT NOT NULL,
  data_json TEXT NOT NULL,
  updated_at_ms INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_test_community_documents_collection
  ON test_community_documents (collection);
