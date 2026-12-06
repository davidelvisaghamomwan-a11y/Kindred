CREATE TABLE IF NOT EXISTS firestore_migration_queue (
  collection_path TEXT PRIMARY KEY,
  parent_document_path TEXT,
  status TEXT NOT NULL DEFAULT 'PENDING',
  next_page_token TEXT,
  documents_seen INTEGER NOT NULL DEFAULT 0,
  discovered_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_firestore_migration_queue_status
  ON firestore_migration_queue(status, discovered_at);