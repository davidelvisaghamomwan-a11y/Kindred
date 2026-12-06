-- Per-source-document reconciliation ledger for the Firestore to D1 import.
CREATE TABLE IF NOT EXISTS firestore_import_ledger (
  source_document_path TEXT PRIMARY KEY,
  source_collection_path TEXT NOT NULL,
  source_document_id TEXT NOT NULL,
  target_table TEXT,
  target_id TEXT,
  status TEXT NOT NULL,
  reason TEXT,
  imported_at TEXT NOT NULL DEFAULT CURRENT_TIMESTAMP
);
CREATE INDEX IF NOT EXISTS idx_firestore_import_ledger_status
  ON firestore_import_ledger(status, source_collection_path);
