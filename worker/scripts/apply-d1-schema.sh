#!/usr/bin/env bash
set -euo pipefail

# Applies only the initial CREATE TABLE / CREATE INDEX schema.
# It does not import, update, or delete application records.
# Run from the repository root after reviewing the target D1 database.

ROOT_DIR="$(git rev-parse --show-toplevel 2>/dev/null || pwd)"
SCHEMA_FILE="$ROOT_DIR/worker/migrations/0001_social_schema.sql"
DATABASE_NAME="kindred-social-db"
EXPECTED_DATABASE_ID="6ec765cf-65e9-404c-8141-9842b50e3308"
WRANGLER_CONFIG="$ROOT_DIR/worker/wrangler.toml"

if [[ ! -f "$SCHEMA_FILE" ]]; then
  echo "ERROR: schema file not found: $SCHEMA_FILE" >&2
  exit 1
fi

if [[ ! -f "$WRANGLER_CONFIG" ]]; then
  echo "ERROR: Wrangler config not found: $WRANGLER_CONFIG" >&2
  exit 1
fi

if ! grep -Fq "database_name = \"$DATABASE_NAME\"" "$WRANGLER_CONFIG" ||
   ! grep -Fq "database_id = \"$EXPECTED_DATABASE_ID\"" "$WRANGLER_CONFIG"; then
  echo "ERROR: worker/wrangler.toml does not match the expected D1 database name and ID." >&2
  exit 1
fi

if [[ "${CONFIRM_KINDRED_D1_SCHEMA:-}" != "apply" ||
      "${CONFIRM_KINDRED_D1_DATABASE_ID:-}" != "$EXPECTED_DATABASE_ID" ]]; then
  cat >&2 <<'NOTICE'
Safety check: this will apply the initial Kindred schema to the REMOTE
Cloudflare D1 database named kindred-social-db.

It creates tables and indexes only. It does not migrate Firestore data.
Review worker/wrangler.toml and the SQL file before proceeding.

To explicitly approve this exact database, run:
  CONFIRM_KINDRED_D1_SCHEMA=apply \
  CONFIRM_KINDRED_D1_DATABASE_ID=$EXPECTED_DATABASE_ID \
  bash worker/scripts/apply-d1-schema.sh
NOTICE
  exit 2
fi

command -v npx >/dev/null 2>&1 || {
  echo "ERROR: npx is required. Install Node.js first." >&2
  exit 1
}

echo "Applying schema to remote D1 database: $DATABASE_NAME"
npx wrangler d1 execute "$DATABASE_NAME" --remote --file="$SCHEMA_FILE" --config="$WRANGLER_CONFIG"

echo "Checking that expected core tables now exist..."
npx wrangler d1 execute "$DATABASE_NAME" --remote --command \
  "SELECT name FROM sqlite_master WHERE type = 'table' AND name IN ('users','public_profiles','follows','posts','comments','stories','matches','messages','moderators','reports') ORDER BY name;" --config="$WRANGLER_CONFIG"

echo "Schema command completed. Review the table list above before any data import."
