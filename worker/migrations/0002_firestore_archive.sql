-- Resumable, lossless Firestore document archive.
-- Firebase Authentication is intentionally out of scope; Firebase UIDs remain canonical.
CREATE TABLE IF NOT EXISTS firestore_document_archive (
  document_path TEXT PRIMARY KEY,
  collection_path TEXT NOT NULL,
  document_id TEXT NOT NULL,
  parent_document_path TEXT,
  fields_json TEXT NOT NULL,
  firestore_create_time TEXT,
  firestore_update_time TEXT,
  archived_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_firestore_archive_collection
  ON firestore_document_archive(collection_path, document_id);
CREATE INDEX IF NOT EXISTS idx_firestore_archive_parent
  ON firestore_document_archive(parent_document_path);
CREATE TABLE IF NOT EXISTS firestore_migration_state (
  migration_key TEXT PRIMARY KEY,
  source_project_id TEXT NOT NULL,
  source_database_id TEXT NOT NULL,
  status TEXT NOT NULL DEFAULT 'PENDING',
  collection_queue_json TEXT NOT NULL DEFAULT '[]',
  active_collection_path TEXT,
  next_page_token TEXT,
  documents_archived INTEGER NOT NULL DEFAULT 0,
  collections_scanned INTEGER NOT NULL DEFAULT 0,
  last_error TEXT,
  started_at TEXT,
  updated_at TEXT NOT NULL
);
