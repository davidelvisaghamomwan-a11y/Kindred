-- Kindred Coins & Gifts wallet schema migration 0002
-- Ledger balances are server-managed. Coin purchases and real-money payouts remain disabled
-- until a verified store/payment and payout provider is integrated.
PRAGMA foreign_keys = ON;

CREATE TABLE IF NOT EXISTS wallet_accounts (
  uid TEXT PRIMARY KEY REFERENCES users(uid) ON DELETE CASCADE,
  coin_balance INTEGER NOT NULL DEFAULT 0 CHECK (coin_balance >= 0),
  gift_balance INTEGER NOT NULL DEFAULT 0 CHECK (gift_balance >= 0),
  pending_withdrawal_balance INTEGER NOT NULL DEFAULT 0 CHECK (pending_withdrawal_balance >= 0),
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);

CREATE TABLE IF NOT EXISTS gift_transfers (
  id TEXT PRIMARY KEY,
  sender_uid TEXT NOT NULL REFERENCES users(uid),
  recipient_uid TEXT NOT NULL REFERENCES users(uid),
  amount_coins INTEGER NOT NULL CHECK (amount_coins > 0),
  message TEXT,
  created_at TEXT NOT NULL,
  CHECK (sender_uid <> recipient_uid)
);
CREATE INDEX IF NOT EXISTS idx_gift_transfers_sender_created ON gift_transfers(sender_uid,created_at DESC);
CREATE INDEX IF NOT EXISTS idx_gift_transfers_recipient_created ON gift_transfers(recipient_uid,created_at DESC);

CREATE TABLE IF NOT EXISTS wallet_transactions (
  id TEXT PRIMARY KEY,
  owner_uid TEXT NOT NULL REFERENCES users(uid) ON DELETE CASCADE,
  entry_type TEXT NOT NULL,
  coin_delta INTEGER NOT NULL DEFAULT 0,
  gift_delta INTEGER NOT NULL DEFAULT 0,
  counterparty_uid TEXT,
  message TEXT,
  created_at TEXT NOT NULL,
  reference_id TEXT
);
CREATE INDEX IF NOT EXISTS idx_wallet_transactions_owner_created ON wallet_transactions(owner_uid,created_at DESC);

CREATE TABLE IF NOT EXISTS gift_withdrawals (
  id TEXT PRIMARY KEY,
  user_uid TEXT NOT NULL REFERENCES users(uid),
  amount_coins INTEGER NOT NULL CHECK (amount_coins > 0),
  status TEXT NOT NULL DEFAULT 'PENDING_REVIEW',
  created_at TEXT NOT NULL,
  updated_at TEXT NOT NULL
);
CREATE INDEX IF NOT EXISTS idx_gift_withdrawals_user_created ON gift_withdrawals(user_uid,created_at DESC);
