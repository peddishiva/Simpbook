-- ============================================================================
-- Simpbook Cloud Sync Migration 001
-- Version: 20261205000100
--
-- Security & Financial Integrity Architecture:
--   1. Non-exposed `ledger` schema holds all four base tables (do NOT add
--      `ledger` to Supabase PostgREST Exposed Schemas).
--   2. All client-facing RPCs live in `public` and execute as SECURITY INVOKER
--      with `SET search_path = ''`, enforcing FORCE ROW LEVEL SECURITY on every
--      statement without bypassing RLS.
--   3. All monetary amounts are strictly integer paise (BIGINT) with explicit
--      overflow/domain bounds matching `FinancialCalculator`.
--   4. Composite primary/foreign keys `(merchant_id, id)` prevent cross-tenant
--      links and cross-tenant existence oracles at the database schema level.
--   5. Financial records are append-only / immutable; deleting a row from
--      `auth.users` sets `ledger.merchants.auth_user_id = NULL` and archives
--      the merchant without ever cascade-deleting financial records.
--   6. Per-merchant serialized `last_sync_seq` + `last_sync_xid` guarantees
--      strict commit-order keyset pagination `(sync_seq, id)` with zero
--      concurrent-commit visibility gaps.
--   7. Data minimization: raw `voice_transcript` and third-party customer
--      `phone_number` are intentionally excluded from cloud tables.
-- ============================================================================

BEGIN;

-- ----------------------------------------------------------------------------
-- 1. Non-Exposed Schema & Base Privileges
-- ----------------------------------------------------------------------------
CREATE SCHEMA IF NOT EXISTS ledger;

REVOKE ALL ON SCHEMA ledger FROM PUBLIC;
REVOKE ALL ON SCHEMA ledger FROM anon;
REVOKE ALL ON SCHEMA ledger FROM authenticated;

-- Required so SECURITY INVOKER RPCs in `public` invoked by `authenticated`
-- can access `ledger.*` tables under FORCE ROW LEVEL SECURITY.
-- IMPORTANT: Keep `ledger` OUT of Supabase PostgREST Exposed Schemas.
GRANT USAGE ON SCHEMA ledger TO authenticated;

-- ----------------------------------------------------------------------------
-- 2. Base Tables (Safe Dependency Order)
-- ----------------------------------------------------------------------------

-- 2.1 Merchants (Decoupled from auth.users CASCADE; holds per-merchant sync_seq)
CREATE TABLE ledger.merchants (
    id uuid PRIMARY KEY,
    auth_user_id uuid UNIQUE REFERENCES auth.users(id) ON DELETE SET NULL,
    shop_name text NOT NULL DEFAULT 'Simpbook'
        CONSTRAINT chk_merchants_shop_name
        CHECK (pg_catalog.length(pg_catalog.btrim(shop_name)) BETWEEN 1 AND 120),
    preferred_language text NOT NULL DEFAULT 'ENGLISH'
        CONSTRAINT chk_merchants_language
        CHECK (preferred_language IN ('ENGLISH', 'HINDI', 'TELUGU')),
    account_status text NOT NULL DEFAULT 'ACTIVE'
        CONSTRAINT chk_merchants_status
        CHECK (account_status IN ('ACTIVE', 'PENDING_DELETION', 'ARCHIVED')),
    last_sync_seq bigint NOT NULL DEFAULT 0
        CONSTRAINT chk_merchants_sync_seq_non_negative
        CHECK (last_sync_seq >= 0),
    last_sync_xid xid8 NULL,
    deletion_requested_at timestamptz NULL,
    retention_until timestamptz NULL,
    created_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    CONSTRAINT chk_merchants_status_timestamps CHECK (
        (account_status = 'ACTIVE'
            AND deletion_requested_at IS NULL
            AND retention_until IS NULL)
        OR (account_status = 'PENDING_DELETION'
            AND deletion_requested_at IS NOT NULL
            AND retention_until IS NOT NULL
            AND retention_until > deletion_requested_at)
        OR (account_status = 'ARCHIVED'
            AND retention_until IS NOT NULL)
    )
);

-- 2.2 Ledger Accounts (Customers & Suppliers; phone_number intentionally omitted)
CREATE TABLE ledger.ledger_accounts (
    merchant_id uuid NOT NULL
        REFERENCES ledger.merchants(id) ON DELETE RESTRICT,
    id text NOT NULL
        CONSTRAINT chk_ledger_accounts_id
        CHECK (pg_catalog.length(pg_catalog.btrim(id)) BETWEEN 1 AND 128),
    idempotency_key text NOT NULL
        CONSTRAINT chk_ledger_accounts_idempotency
        CHECK (pg_catalog.length(pg_catalog.btrim(idempotency_key)) BETWEEN 1 AND 160),
    page_number integer NOT NULL
        CONSTRAINT chk_ledger_accounts_page_number
        CHECK (page_number > 0),
    name text NOT NULL
        CONSTRAINT chk_ledger_accounts_name
        CHECK (pg_catalog.length(pg_catalog.btrim(name)) BETWEEN 1 AND 160),
    account_type text NOT NULL
        CONSTRAINT chk_ledger_accounts_type
        CHECK (account_type IN ('CUSTOMER', 'SUPPLIER')),
    opening_balance_paise bigint NOT NULL
        CONSTRAINT chk_ledger_accounts_opening_balance
        CHECK (opening_balance_paise BETWEEN 0 AND 100000000000),
    village_or_notes text NOT NULL DEFAULT ''
        CONSTRAINT chk_ledger_accounts_notes
        CHECK (pg_catalog.length(village_or_notes) <= 500),
    created_at_epoch_ms bigint NOT NULL
        CONSTRAINT chk_ledger_accounts_created_ms
        CHECK (created_at_epoch_ms > 0),
    updated_at_epoch_ms bigint NOT NULL
        CONSTRAINT chk_ledger_accounts_updated_ms
        CHECK (updated_at_epoch_ms >= created_at_epoch_ms),
    sync_seq bigint NOT NULL
        CONSTRAINT chk_ledger_accounts_sync_seq
        CHECK (sync_seq > 0),
    server_receipt_id uuid NOT NULL DEFAULT pg_catalog.gen_random_uuid(),
    server_updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    PRIMARY KEY (merchant_id, id),
    CONSTRAINT uq_ledger_accounts_idempotency UNIQUE (merchant_id, idempotency_key),
    CONSTRAINT uq_ledger_accounts_page_number UNIQUE (merchant_id, page_number)
);

CREATE INDEX idx_ledger_accounts_pull
    ON ledger.ledger_accounts (merchant_id, sync_seq ASC, id ASC);

-- 2.3 Immutable Ledger Transactions (voice_transcript intentionally omitted)
CREATE TABLE ledger.ledger_transactions (
    merchant_id uuid NOT NULL
        REFERENCES ledger.merchants(id) ON DELETE RESTRICT,
    id text NOT NULL
        CONSTRAINT chk_ledger_tx_id
        CHECK (pg_catalog.length(pg_catalog.btrim(id)) BETWEEN 1 AND 128),
    account_id text NOT NULL,
    idempotency_key text NOT NULL
        CONSTRAINT chk_ledger_tx_idempotency
        CHECK (pg_catalog.length(pg_catalog.btrim(idempotency_key)) BETWEEN 1 AND 160),
    type text NOT NULL
        CONSTRAINT chk_ledger_tx_type
        CHECK (type IN (
            'CREDIT_GIVEN',
            'PAYMENT_RECEIVED',
            'SUPPLIER_PURCHASE',
            'SUPPLIER_PAYMENT'
        )),
    amount_paise bigint NOT NULL
        CONSTRAINT chk_ledger_tx_amount
        CHECK (amount_paise BETWEEN 1 AND 1000000000),
    item_description text NOT NULL
        CONSTRAINT chk_ledger_tx_description
        CHECK (pg_catalog.length(pg_catalog.btrim(item_description)) BETWEEN 1 AND 500),
    transaction_date_epoch_ms bigint NOT NULL
        CONSTRAINT chk_ledger_tx_date_ms
        CHECK (transaction_date_epoch_ms > 0),
    created_at_epoch_ms bigint NOT NULL
        CONSTRAINT chk_ledger_tx_created_ms
        CHECK (created_at_epoch_ms > 0),
    is_backdated boolean NOT NULL DEFAULT false,
    corrects_transaction_id text NULL,
    correction_reason text NULL,
    is_reversed_by_correction boolean NOT NULL DEFAULT false,
    sync_seq bigint NOT NULL
        CONSTRAINT chk_ledger_tx_sync_seq
        CHECK (sync_seq > 0),
    server_receipt_id uuid NOT NULL DEFAULT pg_catalog.gen_random_uuid(),
    server_updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    PRIMARY KEY (merchant_id, id),
    CONSTRAINT uq_ledger_tx_idempotency UNIQUE (merchant_id, idempotency_key),
    CONSTRAINT fk_ledger_tx_account
        FOREIGN KEY (merchant_id, account_id)
        REFERENCES ledger.ledger_accounts (merchant_id, id)
        ON DELETE RESTRICT,
    CONSTRAINT fk_ledger_tx_corrects
        FOREIGN KEY (merchant_id, corrects_transaction_id)
        REFERENCES ledger.ledger_transactions (merchant_id, id)
        ON DELETE RESTRICT,
    CONSTRAINT chk_ledger_tx_no_self_correction
        CHECK (corrects_transaction_id IS NULL OR corrects_transaction_id <> id),
    CONSTRAINT chk_ledger_tx_correction_reason
        CHECK (
            (corrects_transaction_id IS NULL AND correction_reason IS NULL)
            OR (corrects_transaction_id IS NOT NULL
                AND correction_reason IS NOT NULL
                AND pg_catalog.length(pg_catalog.btrim(correction_reason)) BETWEEN 1 AND 500)
        ),
    CONSTRAINT chk_ledger_tx_correction_never_reversed
        CHECK (NOT (corrects_transaction_id IS NOT NULL AND is_reversed_by_correction = true))
);

-- Guarantees at most one correction can ever target a given original transaction.
CREATE UNIQUE INDEX uq_ledger_tx_single_correction_per_original
    ON ledger.ledger_transactions (merchant_id, corrects_transaction_id)
    WHERE corrects_transaction_id IS NOT NULL;

CREATE INDEX idx_ledger_tx_pull
    ON ledger.ledger_transactions (merchant_id, sync_seq ASC, id ASC);

CREATE INDEX idx_ledger_tx_account_date
    ON ledger.ledger_transactions (
        merchant_id,
        account_id,
        transaction_date_epoch_ms DESC,
        created_at_epoch_ms DESC
    );

-- 2.4 Append-Only Audit Logs
CREATE TABLE ledger.audit_logs (
    merchant_id uuid NOT NULL
        REFERENCES ledger.merchants(id) ON DELETE RESTRICT,
    id text NOT NULL
        CONSTRAINT chk_audit_logs_id
        CHECK (pg_catalog.length(pg_catalog.btrim(id)) BETWEEN 1 AND 128),
    account_id text NOT NULL,
    transaction_id text NOT NULL,
    action_type text NOT NULL
        CONSTRAINT chk_audit_logs_action_type
        CHECK (action_type IN ('CREATED', 'CORRECTED')),
    summary text NOT NULL
        CONSTRAINT chk_audit_logs_summary
        CHECK (pg_catalog.length(pg_catalog.btrim(summary)) BETWEEN 1 AND 1000),
    previous_amount_paise bigint NULL
        CONSTRAINT chk_audit_logs_prev_amount
        CHECK (previous_amount_paise IS NULL OR previous_amount_paise BETWEEN 1 AND 1000000000),
    new_amount_paise bigint NOT NULL
        CONSTRAINT chk_audit_logs_new_amount
        CHECK (new_amount_paise BETWEEN 1 AND 1000000000),
    timestamp_epoch_ms bigint NOT NULL
        CONSTRAINT chk_audit_logs_timestamp_ms
        CHECK (timestamp_epoch_ms > 0),
    sync_seq bigint NOT NULL
        CONSTRAINT chk_audit_logs_sync_seq
        CHECK (sync_seq > 0),
    server_updated_at timestamptz NOT NULL DEFAULT pg_catalog.now(),
    PRIMARY KEY (merchant_id, id),
    CONSTRAINT fk_audit_logs_account
        FOREIGN KEY (merchant_id, account_id)
        REFERENCES ledger.ledger_accounts (merchant_id, id)
        ON DELETE RESTRICT,
    CONSTRAINT fk_audit_logs_transaction
        FOREIGN KEY (merchant_id, transaction_id)
        REFERENCES ledger.ledger_transactions (merchant_id, id)
        ON DELETE RESTRICT,
    CONSTRAINT chk_audit_logs_action_amounts
        CHECK (
            (action_type = 'CREATED' AND previous_amount_paise IS NULL)
            OR (action_type = 'CORRECTED' AND previous_amount_paise IS NOT NULL)
        )
);

CREATE INDEX idx_audit_logs_pull
    ON ledger.audit_logs (merchant_id, sync_seq ASC, id ASC);

CREATE INDEX idx_audit_logs_tx
    ON ledger.audit_logs (merchant_id, transaction_id);

-- ----------------------------------------------------------------------------
-- 3. Ownership Helper & Trigger Functions (All Schema-Qualified, search_path='')
-- ----------------------------------------------------------------------------

-- 3.1 Active-merchant RLS helper (SECURITY INVOKER so merchants RLS also runs)
CREATE OR REPLACE FUNCTION ledger.active_merchant_owns(p_merchant_id uuid)
RETURNS boolean
LANGUAGE sql
STABLE
SECURITY INVOKER
SET search_path = ''
AS $$
    SELECT EXISTS (
        SELECT 1
        FROM ledger.merchants m
        WHERE m.id = p_merchant_id
          AND m.auth_user_id = (SELECT auth.uid())
          AND m.account_status = 'ACTIVE'
    );
$$;

REVOKE ALL ON FUNCTION ledger.active_merchant_owns(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION ledger.active_merchant_owns(uuid) TO authenticated;

-- 3.2 Universal No-Delete Trigger Function
CREATE OR REPLACE FUNCTION ledger.trg_forbid_delete()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
BEGIN
    RAISE EXCEPTION 'Financial ledger records cannot be deleted (table: %.%).',
        TG_TABLE_SCHEMA, TG_TABLE_NAME
        USING ERRCODE = '42501';
END;
$$;

REVOKE ALL ON FUNCTION ledger.trg_forbid_delete() FROM PUBLIC, anon, authenticated;

-- 3.3 Merchants BEFORE UPDATE Trigger (Retention Lock + Sequence Guard + Archival)
CREATE OR REPLACE FUNCTION ledger.trg_merchants_before_update()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
BEGIN
    -- System ON DELETE SET NULL from auth.users -> archive merchant, never delete financial data.
    IF OLD.auth_user_id IS NOT NULL AND NEW.auth_user_id IS NULL THEN
        IF current_user IN ('authenticated', 'anon') THEN
            RAISE EXCEPTION 'Authenticated clients cannot clear auth_user_id directly.'
                USING ERRCODE = '42501';
        END IF;
        NEW.id := OLD.id;
        NEW.account_status := 'ARCHIVED';
        NEW.retention_until := GREATEST(
            COALESCE(OLD.retention_until, pg_catalog.now()),
            pg_catalog.now() + INTERVAL '5 years'
        );
        NEW.last_sync_seq := OLD.last_sync_seq;
        NEW.last_sync_xid := OLD.last_sync_xid;
        NEW.created_at := OLD.created_at;
        NEW.updated_at := pg_catalog.now();
        RETURN NEW;
    END IF;

    -- Immutable identity and creation timestamp.
    IF NEW.id IS DISTINCT FROM OLD.id
        OR NEW.auth_user_id IS DISTINCT FROM OLD.auth_user_id
        OR NEW.created_at IS DISTINCT FROM OLD.created_at THEN
        RAISE EXCEPTION 'Merchant identity fields are immutable.'
            USING ERRCODE = '42501';
    END IF;

    -- Archived merchants cannot be modified by authenticated clients.
    IF OLD.account_status = 'ARCHIVED' THEN
        RAISE EXCEPTION 'Archived merchant records are immutable.'
            USING ERRCODE = '42501';
    END IF;

    -- Disallow transitioning directly to ARCHIVED from client roles.
    IF NEW.account_status = 'ARCHIVED' AND current_user IN ('authenticated', 'anon') THEN
        RAISE EXCEPTION 'Clients cannot archive merchants directly.'
            USING ERRCODE = '42501';
    END IF;

    -- Enforce server-controlled deletion/retention timestamps (Fix 2).
    IF OLD.account_status = 'ACTIVE' AND NEW.account_status = 'PENDING_DELETION' THEN
        IF NEW.last_sync_seq IS DISTINCT FROM OLD.last_sync_seq
            OR NEW.last_sync_xid IS DISTINCT FROM OLD.last_sync_xid THEN
            RAISE EXCEPTION 'Cannot mutate sync sequence while requesting deletion.'
                USING ERRCODE = '42501';
        END IF;
        NEW.deletion_requested_at := pg_catalog.now();
        NEW.retention_until := pg_catalog.now() + INTERVAL '30 days';
    ELSIF OLD.account_status = 'PENDING_DELETION' AND NEW.account_status = 'ACTIVE' THEN
        IF OLD.retention_until IS NULL OR pg_catalog.now() >= OLD.retention_until THEN
            RAISE EXCEPTION 'Deletion grace window has expired.'
                USING ERRCODE = '42501';
        END IF;
        IF NEW.last_sync_seq IS DISTINCT FROM OLD.last_sync_seq
            OR NEW.last_sync_xid IS DISTINCT FROM OLD.last_sync_xid THEN
            RAISE EXCEPTION 'Cannot mutate sync sequence while cancelling deletion.'
                USING ERRCODE = '42501';
        END IF;
        NEW.deletion_requested_at := NULL;
        NEW.retention_until := NULL;
    ELSIF OLD.account_status = 'PENDING_DELETION' AND NEW.account_status = 'PENDING_DELETION' THEN
        RAISE EXCEPTION 'Merchant is pending deletion; cancel deletion before modifying.'
            USING ERRCODE = '42501';
    ELSE
        -- ACTIVE -> ACTIVE: deletion/retention fields must remain NULL.
        IF NEW.deletion_requested_at IS NOT NULL OR NEW.retention_until IS NOT NULL THEN
            RAISE EXCEPTION 'Retention timestamps are managed exclusively by deletion lifecycle.'
                USING ERRCODE = '42501';
        END IF;
    END IF;

    -- Strictly monotonic per-merchant sync_seq (+0 or +1 only), bound to current xid.
    IF NEW.last_sync_seq < OLD.last_sync_seq OR NEW.last_sync_seq > OLD.last_sync_seq + 1 THEN
        RAISE EXCEPTION 'Invalid merchant sync sequence transition (% -> %).',
            OLD.last_sync_seq, NEW.last_sync_seq
            USING ERRCODE = '22023';
    END IF;

    IF NEW.last_sync_seq = OLD.last_sync_seq + 1 THEN
        IF NEW.last_sync_xid IS DISTINCT FROM pg_catalog.pg_current_xact_id() THEN
            RAISE EXCEPTION 'Sync sequence advance must bind last_sync_xid to current transaction.'
                USING ERRCODE = '42501';
        END IF;
    ELSIF NEW.last_sync_xid IS DISTINCT FROM OLD.last_sync_xid THEN
        RAISE EXCEPTION 'last_sync_xid may only change when last_sync_seq advances.'
            USING ERRCODE = '42501';
    END IF;

    NEW.updated_at := pg_catalog.now();
    RETURN NEW;
END;
$$;

REVOKE ALL ON FUNCTION ledger.trg_merchants_before_update() FROM PUBLIC, anon, authenticated;

-- 3.4 Ledger Accounts BEFORE INSERT Trigger (Enforces Commit-Ordered sync_seq)
CREATE OR REPLACE FUNCTION ledger.trg_ledger_accounts_before_insert()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
DECLARE
    v_seq bigint;
    v_xid xid8;
BEGIN
    SELECT m.last_sync_seq, m.last_sync_xid
      INTO v_seq, v_xid
      FROM ledger.merchants m
     WHERE m.id = NEW.merchant_id
       AND m.account_status = 'ACTIVE';

    IF NOT FOUND OR v_xid IS DISTINCT FROM pg_catalog.pg_current_xact_id() OR v_seq <= 0 THEN
        RAISE EXCEPTION 'Account writes must execute through a serialized sync RPC.'
            USING ERRCODE = '42501';
    END IF;

    NEW.sync_seq := v_seq;
    NEW.server_updated_at := pg_catalog.now();
    RETURN NEW;
END;
$$;

REVOKE ALL ON FUNCTION ledger.trg_ledger_accounts_before_insert() FROM PUBLIC, anon, authenticated;

-- 3.5 Ledger Accounts BEFORE UPDATE Trigger (Defense-in-Depth; UPDATE is also revoked)
CREATE OR REPLACE FUNCTION ledger.trg_ledger_accounts_forbid_update()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
BEGIN
    RAISE EXCEPTION 'Direct updates to ledger_accounts are disabled.'
        USING ERRCODE = '42501';
END;
$$;

REVOKE ALL ON FUNCTION ledger.trg_ledger_accounts_forbid_update() FROM PUBLIC, anon, authenticated;

-- 3.6 Ledger Transactions BEFORE INSERT Trigger
CREATE OR REPLACE FUNCTION ledger.trg_ledger_tx_before_insert()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
DECLARE
    v_seq bigint;
    v_xid xid8;
    v_account_type text;
    v_orig ledger.ledger_transactions%ROWTYPE;
BEGIN
    -- New transactions must never be inserted pre-reversed (Fix 4).
    IF NEW.is_reversed_by_correction IS DISTINCT FROM false THEN
        RAISE EXCEPTION 'New transactions cannot be inserted as already reversed.'
            USING ERRCODE = '22023';
    END IF;

    SELECT m.last_sync_seq, m.last_sync_xid
      INTO v_seq, v_xid
      FROM ledger.merchants m
     WHERE m.id = NEW.merchant_id
       AND m.account_status = 'ACTIVE';

    IF NOT FOUND OR v_xid IS DISTINCT FROM pg_catalog.pg_current_xact_id() OR v_seq <= 0 THEN
        RAISE EXCEPTION 'Transaction writes must execute through a serialized sync RPC.'
            USING ERRCODE = '42501';
    END IF;

    SELECT a.account_type
      INTO v_account_type
      FROM ledger.ledger_accounts a
     WHERE a.merchant_id = NEW.merchant_id
       AND a.id = NEW.account_id;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'Owning ledger account not found.'
            USING ERRCODE = '23503';
    END IF;

    IF (v_account_type = 'CUSTOMER' AND NEW.type NOT IN ('CREDIT_GIVEN', 'PAYMENT_RECEIVED'))
        OR (v_account_type = 'SUPPLIER' AND NEW.type NOT IN ('SUPPLIER_PURCHASE', 'SUPPLIER_PAYMENT')) THEN
        RAISE EXCEPTION 'Transaction type % is incompatible with % account.',
            NEW.type, v_account_type
            USING ERRCODE = '22023';
    END IF;

    IF NEW.corrects_transaction_id IS NOT NULL THEN
        SELECT *
          INTO v_orig
          FROM ledger.ledger_transactions t
         WHERE t.merchant_id = NEW.merchant_id
           AND t.id = NEW.corrects_transaction_id;

        IF NOT FOUND THEN
            RAISE EXCEPTION 'Original transaction not found for correction.'
                USING ERRCODE = 'P0002';
        END IF;

        IF v_orig.corrects_transaction_id IS NOT NULL THEN
            RAISE EXCEPTION 'CONFLICT_CANNOT_CORRECT_CORRECTION'
                USING ERRCODE = '40902';
        END IF;

        IF v_orig.account_id <> NEW.account_id THEN
            RAISE EXCEPTION 'INVALID_ACCOUNT_MISMATCH'
                USING ERRCODE = '22023';
        END IF;

        IF NEW.transaction_date_epoch_ms <> v_orig.transaction_date_epoch_ms
            OR NEW.is_backdated <> v_orig.is_backdated
            OR NEW.created_at_epoch_ms < v_orig.created_at_epoch_ms THEN
            RAISE EXCEPTION 'Correction metadata does not match original transaction.'
                USING ERRCODE = '22023';
        END IF;
    END IF;

    NEW.sync_seq := v_seq;
    NEW.server_updated_at := pg_catalog.now();
    RETURN NEW;
END;
$$;

REVOKE ALL ON FUNCTION ledger.trg_ledger_tx_before_insert() FROM PUBLIC, anon, authenticated;

-- 3.7 Ledger Transactions BEFORE UPDATE Trigger (Strict Immutability Except Reversal Flag)
CREATE OR REPLACE FUNCTION ledger.trg_ledger_tx_before_update()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
DECLARE
    v_seq bigint;
    v_xid xid8;
BEGIN
    SELECT m.last_sync_seq, m.last_sync_xid
      INTO v_seq, v_xid
      FROM ledger.merchants m
     WHERE m.id = OLD.merchant_id
       AND m.account_status = 'ACTIVE';

    IF NOT FOUND OR v_xid IS DISTINCT FROM pg_catalog.pg_current_xact_id() OR v_seq <= 0 THEN
        RAISE EXCEPTION 'Transaction reversals must execute through a serialized correction RPC.'
            USING ERRCODE = '42501';
    END IF;

    IF OLD.corrects_transaction_id IS NOT NULL THEN
        RAISE EXCEPTION 'CONFLICT_CANNOT_CORRECT_CORRECTION'
            USING ERRCODE = '40902';
    END IF;

    IF OLD.is_reversed_by_correction IS DISTINCT FROM false
        OR NEW.is_reversed_by_correction IS DISTINCT FROM true THEN
        RAISE EXCEPTION 'Only one-way reversal transition (false -> true) is permitted.'
            USING ERRCODE = '42501';
    END IF;

    IF NEW.merchant_id IS DISTINCT FROM OLD.merchant_id
        OR NEW.id IS DISTINCT FROM OLD.id
        OR NEW.account_id IS DISTINCT FROM OLD.account_id
        OR NEW.idempotency_key IS DISTINCT FROM OLD.idempotency_key
        OR NEW.type IS DISTINCT FROM OLD.type
        OR NEW.amount_paise IS DISTINCT FROM OLD.amount_paise
        OR NEW.item_description IS DISTINCT FROM OLD.item_description
        OR NEW.transaction_date_epoch_ms IS DISTINCT FROM OLD.transaction_date_epoch_ms
        OR NEW.created_at_epoch_ms IS DISTINCT FROM OLD.created_at_epoch_ms
        OR NEW.is_backdated IS DISTINCT FROM OLD.is_backdated
        OR NEW.corrects_transaction_id IS DISTINCT FROM OLD.corrects_transaction_id
        OR NEW.correction_reason IS DISTINCT FROM OLD.correction_reason
        OR NEW.server_receipt_id IS DISTINCT FROM OLD.server_receipt_id THEN
        RAISE EXCEPTION 'Financial transaction columns are strictly immutable.'
            USING ERRCODE = '42501';
    END IF;

    NEW.sync_seq := v_seq;
    NEW.server_updated_at := pg_catalog.now();
    RETURN NEW;
END;
$$;

REVOKE ALL ON FUNCTION ledger.trg_ledger_tx_before_update() FROM PUBLIC, anon, authenticated;

-- 3.8 Deferred Constraint Trigger: Reversed Original MUST Have a Matching Correction Row (Fix 4)
CREATE OR REPLACE FUNCTION ledger.trg_ledger_tx_verify_reversal_pair()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM ledger.ledger_transactions c
        WHERE c.merchant_id = NEW.merchant_id
          AND c.corrects_transaction_id = NEW.id
    ) THEN
        RAISE EXCEPTION 'Reversed transaction % lacks a matching correction entry at COMMIT.',
            NEW.id
            USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;

REVOKE ALL ON FUNCTION ledger.trg_ledger_tx_verify_reversal_pair() FROM PUBLIC, anon, authenticated;

-- 3.9 Deferred Constraint Trigger: Correction Row MUST Have Original Marked Reversed (Fix 4)
CREATE OR REPLACE FUNCTION ledger.trg_ledger_tx_verify_correction_reverses_orig()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
BEGIN
    IF NOT EXISTS (
        SELECT 1
        FROM ledger.ledger_transactions o
        WHERE o.merchant_id = NEW.merchant_id
          AND o.id = NEW.corrects_transaction_id
          AND o.is_reversed_by_correction = true
          AND o.corrects_transaction_id IS NULL
    ) THEN
        RAISE EXCEPTION 'Correction % committed without reversing original transaction %.',
            NEW.id, NEW.corrects_transaction_id
            USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;

REVOKE ALL ON FUNCTION ledger.trg_ledger_tx_verify_correction_reverses_orig() FROM PUBLIC, anon, authenticated;

-- 3.10 Deferred Constraint Trigger: Every Transaction MUST Have a Matching Audit Log (Fix 4)
CREATE OR REPLACE FUNCTION ledger.trg_ledger_tx_verify_audit_log()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
DECLARE
    v_expected_action text;
BEGIN
    v_expected_action := CASE
        WHEN NEW.corrects_transaction_id IS NULL THEN 'CREATED'
        ELSE 'CORRECTED'
    END;

    IF NOT EXISTS (
        SELECT 1
        FROM ledger.audit_logs a
        WHERE a.merchant_id = NEW.merchant_id
          AND a.account_id = NEW.account_id
          AND a.transaction_id = NEW.id
          AND a.action_type = v_expected_action
    ) THEN
        RAISE EXCEPTION 'Transaction % committed without required % audit log.',
            NEW.id, v_expected_action
            USING ERRCODE = '23514';
    END IF;
    RETURN NULL;
END;
$$;

REVOKE ALL ON FUNCTION ledger.trg_ledger_tx_verify_audit_log() FROM PUBLIC, anon, authenticated;

-- 3.11 Audit Logs BEFORE INSERT & BEFORE UPDATE Triggers (Strictly Append-Only)
CREATE OR REPLACE FUNCTION ledger.trg_audit_logs_before_insert()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
DECLARE
    v_seq bigint;
    v_xid xid8;
BEGIN
    SELECT m.last_sync_seq, m.last_sync_xid
      INTO v_seq, v_xid
      FROM ledger.merchants m
     WHERE m.id = NEW.merchant_id
       AND m.account_status = 'ACTIVE';

    IF NOT FOUND OR v_xid IS DISTINCT FROM pg_catalog.pg_current_xact_id() OR v_seq <= 0 THEN
        RAISE EXCEPTION 'Audit log writes must execute through a serialized sync RPC.'
            USING ERRCODE = '42501';
    END IF;

    NEW.sync_seq := v_seq;
    NEW.server_updated_at := pg_catalog.now();
    RETURN NEW;
END;
$$;

REVOKE ALL ON FUNCTION ledger.trg_audit_logs_before_insert() FROM PUBLIC, anon, authenticated;

CREATE OR REPLACE FUNCTION ledger.trg_audit_logs_forbid_update()
RETURNS trigger
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
BEGIN
    RAISE EXCEPTION 'Audit logs are strictly append-only and cannot be updated.'
        USING ERRCODE = '42501';
END;
$$;

REVOKE ALL ON FUNCTION ledger.trg_audit_logs_forbid_update() FROM PUBLIC, anon, authenticated;

-- ----------------------------------------------------------------------------
-- 4. Attach Triggers
-- ----------------------------------------------------------------------------

-- Merchants
CREATE TRIGGER trg_merchants_before_update
    BEFORE UPDATE ON ledger.merchants
    FOR EACH ROW
    EXECUTE FUNCTION ledger.trg_merchants_before_update();

CREATE TRIGGER trg_merchants_forbid_delete
    BEFORE DELETE ON ledger.merchants
    FOR EACH ROW
    EXECUTE FUNCTION ledger.trg_forbid_delete();

-- Ledger Accounts
CREATE TRIGGER trg_ledger_accounts_before_insert
    BEFORE INSERT ON ledger.ledger_accounts
    FOR EACH ROW
    EXECUTE FUNCTION ledger.trg_ledger_accounts_before_insert();

CREATE TRIGGER trg_ledger_accounts_forbid_update
    BEFORE UPDATE ON ledger.ledger_accounts
    FOR EACH ROW
    EXECUTE FUNCTION ledger.trg_ledger_accounts_forbid_update();

CREATE TRIGGER trg_ledger_accounts_forbid_delete
    BEFORE DELETE ON ledger.ledger_accounts
    FOR EACH ROW
    EXECUTE FUNCTION ledger.trg_forbid_delete();

-- Ledger Transactions
CREATE TRIGGER trg_ledger_tx_before_insert
    BEFORE INSERT ON ledger.ledger_transactions
    FOR EACH ROW
    EXECUTE FUNCTION ledger.trg_ledger_tx_before_insert();

CREATE TRIGGER trg_ledger_tx_before_update
    BEFORE UPDATE ON ledger.ledger_transactions
    FOR EACH ROW
    EXECUTE FUNCTION ledger.trg_ledger_tx_before_update();

CREATE TRIGGER trg_ledger_tx_forbid_delete
    BEFORE DELETE ON ledger.ledger_transactions
    FOR EACH ROW
    EXECUTE FUNCTION ledger.trg_forbid_delete();

CREATE CONSTRAINT TRIGGER trg_ledger_tx_verify_reversal_pair
    AFTER UPDATE OF is_reversed_by_correction ON ledger.ledger_transactions
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW
    WHEN (NEW.is_reversed_by_correction = true)
    EXECUTE FUNCTION ledger.trg_ledger_tx_verify_reversal_pair();

CREATE CONSTRAINT TRIGGER trg_ledger_tx_verify_correction_reverses_orig
    AFTER INSERT ON ledger.ledger_transactions
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW
    WHEN (NEW.corrects_transaction_id IS NOT NULL)
    EXECUTE FUNCTION ledger.trg_ledger_tx_verify_correction_reverses_orig();

CREATE CONSTRAINT TRIGGER trg_ledger_tx_verify_audit_log
    AFTER INSERT ON ledger.ledger_transactions
    DEFERRABLE INITIALLY DEFERRED
    FOR EACH ROW
    EXECUTE FUNCTION ledger.trg_ledger_tx_verify_audit_log();

-- Audit Logs
CREATE TRIGGER trg_audit_logs_before_insert
    BEFORE INSERT ON ledger.audit_logs
    FOR EACH ROW
    EXECUTE FUNCTION ledger.trg_audit_logs_before_insert();

CREATE TRIGGER trg_audit_logs_forbid_update
    BEFORE UPDATE ON ledger.audit_logs
    FOR EACH ROW
    EXECUTE FUNCTION ledger.trg_audit_logs_forbid_update();

CREATE TRIGGER trg_audit_logs_forbid_delete
    BEFORE DELETE ON ledger.audit_logs
    FOR EACH ROW
    EXECUTE FUNCTION ledger.trg_forbid_delete();

-- ----------------------------------------------------------------------------
-- 5. Least-Privilege Table Grants & FORCE ROW LEVEL SECURITY
-- ----------------------------------------------------------------------------

-- Revoke everything first across all 4 tables.
REVOKE ALL ON TABLE ledger.merchants FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE ledger.ledger_accounts FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE ledger.ledger_transactions FROM PUBLIC, anon, authenticated;
REVOKE ALL ON TABLE ledger.audit_logs FROM PUBLIC, anon, authenticated;

-- Grant strictly minimal privileges needed by SECURITY INVOKER RPCs (Fix 3).
GRANT SELECT, INSERT, UPDATE ON TABLE ledger.merchants TO authenticated;
GRANT SELECT, INSERT         ON TABLE ledger.ledger_accounts TO authenticated;
GRANT SELECT, INSERT, UPDATE ON TABLE ledger.ledger_transactions TO authenticated;
GRANT SELECT, INSERT         ON TABLE ledger.audit_logs TO authenticated;

-- Enable AND Force RLS on all four base tables.
ALTER TABLE ledger.merchants ENABLE ROW LEVEL SECURITY;
ALTER TABLE ledger.merchants FORCE ROW LEVEL SECURITY;

ALTER TABLE ledger.ledger_accounts ENABLE ROW LEVEL SECURITY;
ALTER TABLE ledger.ledger_accounts FORCE ROW LEVEL SECURITY;

ALTER TABLE ledger.ledger_transactions ENABLE ROW LEVEL SECURITY;
ALTER TABLE ledger.ledger_transactions FORCE ROW LEVEL SECURITY;

ALTER TABLE ledger.audit_logs ENABLE ROW LEVEL SECURITY;
ALTER TABLE ledger.audit_logs FORCE ROW LEVEL SECURITY;

-- 5.1 Policies: ledger.merchants
CREATE POLICY merchants_select_own
    ON ledger.merchants
    FOR SELECT
    TO authenticated
    USING (
        auth_user_id = (SELECT auth.uid())
        AND account_status IN ('ACTIVE', 'PENDING_DELETION')
    );

CREATE POLICY merchants_insert_self
    ON ledger.merchants
    FOR INSERT
    TO authenticated
    WITH CHECK (
        id = (SELECT auth.uid())
        AND auth_user_id = (SELECT auth.uid())
        AND account_status = 'ACTIVE'
        AND last_sync_seq = 0
        AND last_sync_xid IS NULL
        AND deletion_requested_at IS NULL
        AND retention_until IS NULL
    );

CREATE POLICY merchants_update_own
    ON ledger.merchants
    FOR UPDATE
    TO authenticated
    USING (
        auth_user_id = (SELECT auth.uid())
        AND account_status IN ('ACTIVE', 'PENDING_DELETION')
    )
    WITH CHECK (
        auth_user_id = (SELECT auth.uid())
        AND account_status IN ('ACTIVE', 'PENDING_DELETION')
    );

-- 5.2 Policies: ledger.ledger_accounts
CREATE POLICY ledger_accounts_select_own
    ON ledger.ledger_accounts
    FOR SELECT
    TO authenticated
    USING (ledger.active_merchant_owns(merchant_id));

CREATE POLICY ledger_accounts_insert_own
    ON ledger.ledger_accounts
    FOR INSERT
    TO authenticated
    WITH CHECK (ledger.active_merchant_owns(merchant_id));

-- 5.3 Policies: ledger.ledger_transactions
CREATE POLICY ledger_transactions_select_own
    ON ledger.ledger_transactions
    FOR SELECT
    TO authenticated
    USING (ledger.active_merchant_owns(merchant_id));

CREATE POLICY ledger_transactions_insert_own
    ON ledger.ledger_transactions
    FOR INSERT
    TO authenticated
    WITH CHECK (ledger.active_merchant_owns(merchant_id));

CREATE POLICY ledger_transactions_update_reversal_own
    ON ledger.ledger_transactions
    FOR UPDATE
    TO authenticated
    USING (
        ledger.active_merchant_owns(merchant_id)
        AND is_reversed_by_correction = false
        AND corrects_transaction_id IS NULL
    )
    WITH CHECK (
        ledger.active_merchant_owns(merchant_id)
        AND is_reversed_by_correction = true
        AND corrects_transaction_id IS NULL
    );

-- 5.4 Policies: ledger.audit_logs
CREATE POLICY audit_logs_select_own
    ON ledger.audit_logs
    FOR SELECT
    TO authenticated
    USING (ledger.active_merchant_owns(merchant_id));

CREATE POLICY audit_logs_insert_own
    ON ledger.audit_logs
    FOR INSERT
    TO authenticated
    WITH CHECK (ledger.active_merchant_owns(merchant_id));

-- ----------------------------------------------------------------------------
-- 6. Validated Public SECURITY INVOKER RPCs (search_path = '')
-- ----------------------------------------------------------------------------

-- 6.1 Bootstrap or Retrieve Active Merchant Profile
CREATE OR REPLACE FUNCTION public.rpc_bootstrap_merchant(
    p_shop_name text DEFAULT 'Simpbook',
    p_preferred_language text DEFAULT 'ENGLISH'
)
RETURNS TABLE (
    merchant_id uuid,
    shop_name text,
    preferred_language text,
    account_status text,
    last_sync_seq bigint
)
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
DECLARE
    v_uid uuid;
    v_clean_name text;
    v_clean_lang text;
    v_merchant ledger.merchants%ROWTYPE;
BEGIN
    SET LOCAL lock_timeout = '5s';

    v_uid := auth.uid();
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED' USING ERRCODE = '28000';
    END IF;

    v_clean_name := COALESCE(NULLIF(pg_catalog.btrim(p_shop_name), ''), 'Simpbook');
    v_clean_lang := COALESCE(NULLIF(pg_catalog.btrim(p_preferred_language), ''), 'ENGLISH');

    IF v_clean_lang NOT IN ('ENGLISH', 'HINDI', 'TELUGU') THEN
        RAISE EXCEPTION 'INVALID_PREFERRED_LANGUAGE' USING ERRCODE = '22023';
    END IF;

    SELECT *
      INTO v_merchant
      FROM ledger.merchants m
     WHERE m.auth_user_id = v_uid;

    IF NOT FOUND THEN
        INSERT INTO ledger.merchants (
            id,
            auth_user_id,
            shop_name,
            preferred_language,
            account_status,
            last_sync_seq,
            last_sync_xid
        )
        VALUES (
            v_uid,
            v_uid,
            v_clean_name,
            v_clean_lang,
            'ACTIVE',
            0,
            NULL
        )
        ON CONFLICT (id) DO NOTHING;

        SELECT *
          INTO v_merchant
          FROM ledger.merchants m
         WHERE m.auth_user_id = v_uid;

        IF NOT FOUND THEN
            RAISE EXCEPTION 'MERCHANT_NOT_ACCESSIBLE' USING ERRCODE = '42501';
        END IF;
    END IF;

    RETURN QUERY
    SELECT
        v_merchant.id,
        v_merchant.shop_name,
        v_merchant.preferred_language,
        v_merchant.account_status,
        v_merchant.last_sync_seq;
END;
$$;

REVOKE ALL ON FUNCTION public.rpc_bootstrap_merchant(text, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.rpc_bootstrap_merchant(text, text) TO authenticated;

-- 6.2 Sync Account Creation (Idempotent + Page-Number Collision Auto-Reallocation)
CREATE OR REPLACE FUNCTION public.rpc_sync_create_account(
    p_id text,
    p_idempotency_key text,
    p_page_number integer,
    p_name text,
    p_account_type text,
    p_opening_balance_paise bigint,
    p_village_or_notes text,
    p_created_at_epoch_ms bigint,
    p_updated_at_epoch_ms bigint
)
RETURNS TABLE (
    entity_id text,
    idempotency_key text,
    server_receipt_id uuid,
    server_timestamp_epoch_ms bigint,
    was_duplicate boolean,
    resolved_page_number integer,
    sync_seq bigint
)
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
DECLARE
    v_uid uuid;
    v_merchant_id uuid;
    v_existing ledger.ledger_accounts%ROWTYPE;
    v_next_seq bigint;
    v_resolved_page integer;
    v_inserted ledger.ledger_accounts%ROWTYPE;
    v_clean_id text;
    v_clean_idem text;
    v_clean_name text;
    v_clean_notes text;
BEGIN
    SET LOCAL lock_timeout = '5s';

    v_uid := auth.uid();
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED' USING ERRCODE = '28000';
    END IF;

    SELECT m.id
      INTO v_merchant_id
      FROM ledger.merchants m
     WHERE m.auth_user_id = v_uid
       AND m.account_status = 'ACTIVE';

    IF NOT FOUND THEN
        RAISE EXCEPTION 'ACTIVE_MERCHANT_NOT_FOUND' USING ERRCODE = '28000';
    END IF;

    v_clean_id := pg_catalog.btrim(COALESCE(p_id, ''));
    v_clean_idem := pg_catalog.btrim(COALESCE(p_idempotency_key, ''));
    v_clean_name := pg_catalog.btrim(COALESCE(p_name, ''));
    v_clean_notes := pg_catalog.btrim(COALESCE(p_village_or_notes, ''));

    IF v_clean_id = '' OR v_clean_idem = '' OR v_clean_name = '' THEN
        RAISE EXCEPTION 'INVALID_ACCOUNT_PARAMETERS' USING ERRCODE = '22023';
    END IF;

    -- Fast-path idempotency check before acquiring merchant lock.
    -- `page_number` is excluded because the server may auto-reallocate it on
    -- offline collisions; all immutable request fields must match identically.
    SELECT *
      INTO v_existing
      FROM ledger.ledger_accounts a
     WHERE a.merchant_id = v_merchant_id
       AND a.idempotency_key = v_clean_idem;

    IF FOUND THEN
        IF v_existing.id IS DISTINCT FROM v_clean_id
            OR v_existing.name IS DISTINCT FROM v_clean_name
            OR v_existing.account_type IS DISTINCT FROM p_account_type
            OR v_existing.opening_balance_paise IS DISTINCT FROM p_opening_balance_paise
            OR v_existing.village_or_notes IS DISTINCT FROM v_clean_notes
            OR v_existing.created_at_epoch_ms IS DISTINCT FROM p_created_at_epoch_ms
            OR v_existing.updated_at_epoch_ms IS DISTINCT FROM p_updated_at_epoch_ms THEN
            RAISE EXCEPTION 'IDEMPOTENCY_KEY_REUSE_MISMATCH' USING ERRCODE = '40903';
        END IF;
        RETURN QUERY
        SELECT
            v_existing.id,
            v_existing.idempotency_key,
            v_existing.server_receipt_id,
            (pg_catalog.floor(EXTRACT(EPOCH FROM v_existing.server_updated_at) * 1000))::bigint,
            true,
            v_existing.page_number,
            v_existing.sync_seq;
        RETURN;
    END IF;

    -- Deterministic lock order #1: lock merchant row FOR UPDATE.
    PERFORM 1
      FROM ledger.merchants m
     WHERE m.id = v_merchant_id
       AND m.auth_user_id = v_uid
       AND m.account_status = 'ACTIVE'
       FOR UPDATE;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'ACTIVE_MERCHANT_NOT_FOUND' USING ERRCODE = '28000';
    END IF;

    -- Re-check idempotency after acquiring lock to catch concurrent retry.
    SELECT *
      INTO v_existing
      FROM ledger.ledger_accounts a
     WHERE a.merchant_id = v_merchant_id
       AND a.idempotency_key = v_clean_idem;

    IF FOUND THEN
        IF v_existing.id IS DISTINCT FROM v_clean_id
            OR v_existing.name IS DISTINCT FROM v_clean_name
            OR v_existing.account_type IS DISTINCT FROM p_account_type
            OR v_existing.opening_balance_paise IS DISTINCT FROM p_opening_balance_paise
            OR v_existing.village_or_notes IS DISTINCT FROM v_clean_notes
            OR v_existing.created_at_epoch_ms IS DISTINCT FROM p_created_at_epoch_ms
            OR v_existing.updated_at_epoch_ms IS DISTINCT FROM p_updated_at_epoch_ms THEN
            RAISE EXCEPTION 'IDEMPOTENCY_KEY_REUSE_MISMATCH' USING ERRCODE = '40903';
        END IF;
        RETURN QUERY
        SELECT
            v_existing.id,
            v_existing.idempotency_key,
            v_existing.server_receipt_id,
            (pg_catalog.floor(EXTRACT(EPOCH FROM v_existing.server_updated_at) * 1000))::bigint,
            true,
            v_existing.page_number,
            v_existing.sync_seq;
        RETURN;
    END IF;

    -- Validate business bounds matching Kotlin domain rules + overflow cap.
    IF p_account_type IS NULL OR p_account_type NOT IN ('CUSTOMER', 'SUPPLIER') THEN
        RAISE EXCEPTION 'INVALID_ACCOUNT_TYPE' USING ERRCODE = '22023';
    END IF;

    IF p_opening_balance_paise IS NULL
        OR p_opening_balance_paise < 0
        OR p_opening_balance_paise > 100000000000 THEN
        RAISE EXCEPTION 'INVALID_OPENING_BALANCE_PAISE' USING ERRCODE = '22023';
    END IF;

    IF p_page_number IS NULL OR p_page_number <= 0 THEN
        RAISE EXCEPTION 'INVALID_PAGE_NUMBER' USING ERRCODE = '22023';
    END IF;

    IF p_created_at_epoch_ms IS NULL
        OR p_created_at_epoch_ms <= 0
        OR p_updated_at_epoch_ms IS NULL
        OR p_updated_at_epoch_ms < p_created_at_epoch_ms THEN
        RAISE EXCEPTION 'INVALID_ACCOUNT_TIMESTAMPS' USING ERRCODE = '22023';
    END IF;

    IF EXISTS (
        SELECT 1
        FROM ledger.ledger_accounts a
        WHERE a.merchant_id = v_merchant_id
          AND a.id = v_clean_id
    ) THEN
        RAISE EXCEPTION 'ACCOUNT_ID_ALREADY_EXISTS' USING ERRCODE = '40903';
    END IF;

    -- Resolve page_number collisions safely without losing either offline account.
    IF EXISTS (
        SELECT 1
        FROM ledger.ledger_accounts a
        WHERE a.merchant_id = v_merchant_id
          AND a.page_number = p_page_number
    ) THEN
        SELECT COALESCE(pg_catalog.max(a.page_number), 0) + 1
          INTO v_resolved_page
          FROM ledger.ledger_accounts a
         WHERE a.merchant_id = v_merchant_id;
    ELSE
        v_resolved_page := p_page_number;
    END IF;

    -- Advance commit-ordered per-merchant sync_seq bound to current xid.
    UPDATE ledger.merchants m
       SET last_sync_seq = m.last_sync_seq + 1,
           last_sync_xid = pg_catalog.pg_current_xact_id()
     WHERE m.id = v_merchant_id
       AND m.auth_user_id = v_uid
       AND m.account_status = 'ACTIVE'
    RETURNING m.last_sync_seq INTO v_next_seq;

    INSERT INTO ledger.ledger_accounts (
        merchant_id,
        id,
        idempotency_key,
        page_number,
        name,
        account_type,
        opening_balance_paise,
        village_or_notes,
        created_at_epoch_ms,
        updated_at_epoch_ms,
        sync_seq
    )
    VALUES (
        v_merchant_id,
        v_clean_id,
        v_clean_idem,
        v_resolved_page,
        v_clean_name,
        p_account_type,
        p_opening_balance_paise,
        v_clean_notes,
        p_created_at_epoch_ms,
        p_updated_at_epoch_ms,
        v_next_seq
    )
    RETURNING * INTO v_inserted;

    RETURN QUERY
    SELECT
        v_inserted.id,
        v_inserted.idempotency_key,
        v_inserted.server_receipt_id,
        (pg_catalog.floor(EXTRACT(EPOCH FROM v_inserted.server_updated_at) * 1000))::bigint,
        false,
        v_inserted.page_number,
        v_inserted.sync_seq;
END;
$$;

REVOKE ALL ON FUNCTION public.rpc_sync_create_account(
    text, text, integer, text, text, bigint, text, bigint, bigint
) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.rpc_sync_create_account(
    text, text, integer, text, text, bigint, text, bigint, bigint
) TO authenticated;

-- 6.3 Sync Confirmed Transaction + CREATED Audit Log (Atomic & Idempotent)
CREATE OR REPLACE FUNCTION public.rpc_sync_record_transaction(
    p_id text,
    p_account_id text,
    p_idempotency_key text,
    p_type text,
    p_amount_paise bigint,
    p_item_description text,
    p_transaction_date_epoch_ms bigint,
    p_created_at_epoch_ms bigint,
    p_is_backdated boolean,
    p_audit_log_id text,
    p_audit_summary text
)
RETURNS TABLE (
    entity_id text,
    idempotency_key text,
    server_receipt_id uuid,
    server_timestamp_epoch_ms bigint,
    was_duplicate boolean,
    sync_seq bigint
)
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
DECLARE
    v_uid uuid;
    v_merchant_id uuid;
    v_existing ledger.ledger_transactions%ROWTYPE;
    v_account_type text;
    v_next_seq bigint;
    v_inserted ledger.ledger_transactions%ROWTYPE;
    v_now_ms bigint;
    v_clean_id text;
    v_clean_acc_id text;
    v_clean_idem text;
    v_clean_desc text;
    v_clean_audit_id text;
    v_clean_audit_summary text;
    v_clean_is_backdated boolean;
BEGIN
    SET LOCAL lock_timeout = '5s';

    v_uid := auth.uid();
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED' USING ERRCODE = '28000';
    END IF;

    SELECT m.id
      INTO v_merchant_id
      FROM ledger.merchants m
     WHERE m.auth_user_id = v_uid
       AND m.account_status = 'ACTIVE';

    IF NOT FOUND THEN
        RAISE EXCEPTION 'ACTIVE_MERCHANT_NOT_FOUND' USING ERRCODE = '28000';
    END IF;

    v_clean_id := pg_catalog.btrim(COALESCE(p_id, ''));
    v_clean_acc_id := pg_catalog.btrim(COALESCE(p_account_id, ''));
    v_clean_idem := pg_catalog.btrim(COALESCE(p_idempotency_key, ''));
    v_clean_desc := pg_catalog.btrim(COALESCE(p_item_description, ''));
    v_clean_audit_id := pg_catalog.btrim(COALESCE(p_audit_log_id, ''));
    v_clean_audit_summary := pg_catalog.btrim(COALESCE(p_audit_summary, ''));
    v_clean_is_backdated := COALESCE(p_is_backdated, false);

    IF v_clean_id = '' OR v_clean_acc_id = '' OR v_clean_idem = ''
        OR v_clean_desc = '' OR v_clean_audit_id = '' OR v_clean_audit_summary = '' THEN
        RAISE EXCEPTION 'INVALID_TRANSACTION_PARAMETERS' USING ERRCODE = '22023';
    END IF;

    -- Fast-path idempotency check (complete normalized immutable tx + audit payload comparison).
    SELECT *
      INTO v_existing
      FROM ledger.ledger_transactions t
     WHERE t.merchant_id = v_merchant_id
       AND t.idempotency_key = v_clean_idem;

    IF FOUND THEN
        IF v_existing.id IS DISTINCT FROM v_clean_id
            OR v_existing.account_id IS DISTINCT FROM v_clean_acc_id
            OR v_existing.type IS DISTINCT FROM p_type
            OR v_existing.amount_paise IS DISTINCT FROM p_amount_paise
            OR v_existing.item_description IS DISTINCT FROM v_clean_desc
            OR v_existing.transaction_date_epoch_ms IS DISTINCT FROM p_transaction_date_epoch_ms
            OR v_existing.created_at_epoch_ms IS DISTINCT FROM p_created_at_epoch_ms
            OR v_existing.is_backdated IS DISTINCT FROM v_clean_is_backdated
            OR v_existing.corrects_transaction_id IS NOT NULL
            OR v_existing.correction_reason IS NOT NULL
            OR NOT EXISTS (
                SELECT 1
                  FROM ledger.audit_logs a
                 WHERE a.merchant_id = v_merchant_id
                   AND a.id = v_clean_audit_id
                   AND a.account_id = v_clean_acc_id
                   AND a.transaction_id = v_existing.id
                   AND a.action_type = 'CREATED'
                   AND a.summary = v_clean_audit_summary
                   AND a.previous_amount_paise IS NULL
                   AND a.new_amount_paise = p_amount_paise
                   AND a.timestamp_epoch_ms = p_created_at_epoch_ms
            ) THEN
            RAISE EXCEPTION 'IDEMPOTENCY_KEY_REUSE_MISMATCH' USING ERRCODE = '40903';
        END IF;
        RETURN QUERY
        SELECT
            v_existing.id,
            v_existing.idempotency_key,
            v_existing.server_receipt_id,
            (pg_catalog.floor(EXTRACT(EPOCH FROM v_existing.server_updated_at) * 1000))::bigint,
            true,
            v_existing.sync_seq;
        RETURN;
    END IF;

    -- Deterministic lock order #1: lock merchant row FOR UPDATE.
    PERFORM 1
      FROM ledger.merchants m
     WHERE m.id = v_merchant_id
       AND m.auth_user_id = v_uid
       AND m.account_status = 'ACTIVE'
       FOR UPDATE;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'ACTIVE_MERCHANT_NOT_FOUND' USING ERRCODE = '28000';
    END IF;

    -- Re-check idempotency after lock (identical full normalized tx + audit payload check).
    SELECT *
      INTO v_existing
      FROM ledger.ledger_transactions t
     WHERE t.merchant_id = v_merchant_id
       AND t.idempotency_key = v_clean_idem;

    IF FOUND THEN
        IF v_existing.id IS DISTINCT FROM v_clean_id
            OR v_existing.account_id IS DISTINCT FROM v_clean_acc_id
            OR v_existing.type IS DISTINCT FROM p_type
            OR v_existing.amount_paise IS DISTINCT FROM p_amount_paise
            OR v_existing.item_description IS DISTINCT FROM v_clean_desc
            OR v_existing.transaction_date_epoch_ms IS DISTINCT FROM p_transaction_date_epoch_ms
            OR v_existing.created_at_epoch_ms IS DISTINCT FROM p_created_at_epoch_ms
            OR v_existing.is_backdated IS DISTINCT FROM v_clean_is_backdated
            OR v_existing.corrects_transaction_id IS NOT NULL
            OR v_existing.correction_reason IS NOT NULL
            OR NOT EXISTS (
                SELECT 1
                  FROM ledger.audit_logs a
                 WHERE a.merchant_id = v_merchant_id
                   AND a.id = v_clean_audit_id
                   AND a.account_id = v_clean_acc_id
                   AND a.transaction_id = v_existing.id
                   AND a.action_type = 'CREATED'
                   AND a.summary = v_clean_audit_summary
                   AND a.previous_amount_paise IS NULL
                   AND a.new_amount_paise = p_amount_paise
                   AND a.timestamp_epoch_ms = p_created_at_epoch_ms
            ) THEN
            RAISE EXCEPTION 'IDEMPOTENCY_KEY_REUSE_MISMATCH' USING ERRCODE = '40903';
        END IF;
        RETURN QUERY
        SELECT
            v_existing.id,
            v_existing.idempotency_key,
            v_existing.server_receipt_id,
            (pg_catalog.floor(EXTRACT(EPOCH FROM v_existing.server_updated_at) * 1000))::bigint,
            true,
            v_existing.sync_seq;
        RETURN;
    END IF;

    -- Verify owning account exists for authenticated merchant.
    SELECT a.account_type
      INTO v_account_type
      FROM ledger.ledger_accounts a
     WHERE a.merchant_id = v_merchant_id
       AND a.id = v_clean_acc_id;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'ACCOUNT_NOT_FOUND' USING ERRCODE = 'P0002';
    END IF;

    -- Validate amount, type, and date bounds matching FinancialCalculator.
    IF p_amount_paise IS NULL OR p_amount_paise < 1 OR p_amount_paise > 1000000000 THEN
        RAISE EXCEPTION 'INVALID_AMOUNT_PAISE' USING ERRCODE = '22023';
    END IF;

    IF p_type IS NULL
        OR (v_account_type = 'CUSTOMER' AND p_type NOT IN ('CREDIT_GIVEN', 'PAYMENT_RECEIVED'))
        OR (v_account_type = 'SUPPLIER' AND p_type NOT IN ('SUPPLIER_PURCHASE', 'SUPPLIER_PAYMENT')) THEN
        RAISE EXCEPTION 'INVALID_TRANSACTION_TYPE_FOR_ACCOUNT' USING ERRCODE = '22023';
    END IF;

    v_now_ms := (pg_catalog.floor(EXTRACT(EPOCH FROM pg_catalog.now()) * 1000))::bigint;
    IF p_transaction_date_epoch_ms IS NULL
        OR p_transaction_date_epoch_ms <= 0
        OR p_transaction_date_epoch_ms > (v_now_ms + 300000)
        OR p_transaction_date_epoch_ms < (v_now_ms - 315360000000) THEN
        RAISE EXCEPTION 'INVALID_TRANSACTION_DATE' USING ERRCODE = '22023';
    END IF;

    IF p_created_at_epoch_ms IS NULL OR p_created_at_epoch_ms <= 0 THEN
        RAISE EXCEPTION 'INVALID_CREATED_TIMESTAMP' USING ERRCODE = '22023';
    END IF;

    IF EXISTS (
        SELECT 1
        FROM ledger.ledger_transactions t
        WHERE t.merchant_id = v_merchant_id
          AND t.id = v_clean_id
    ) THEN
        RAISE EXCEPTION 'TRANSACTION_ID_ALREADY_EXISTS' USING ERRCODE = '40903';
    END IF;

    -- Advance commit-ordered per-merchant sync_seq bound to current xid.
    UPDATE ledger.merchants m
       SET last_sync_seq = m.last_sync_seq + 1,
           last_sync_xid = pg_catalog.pg_current_xact_id()
     WHERE m.id = v_merchant_id
       AND m.auth_user_id = v_uid
       AND m.account_status = 'ACTIVE'
    RETURNING m.last_sync_seq INTO v_next_seq;

    INSERT INTO ledger.ledger_transactions (
        merchant_id,
        id,
        account_id,
        idempotency_key,
        type,
        amount_paise,
        item_description,
        transaction_date_epoch_ms,
        created_at_epoch_ms,
        is_backdated,
        corrects_transaction_id,
        correction_reason,
        is_reversed_by_correction,
        sync_seq
    )
    VALUES (
        v_merchant_id,
        v_clean_id,
        v_clean_acc_id,
        v_clean_idem,
        p_type,
        p_amount_paise,
        v_clean_desc,
        p_transaction_date_epoch_ms,
        p_created_at_epoch_ms,
        v_clean_is_backdated,
        NULL,
        NULL,
        false,
        v_next_seq
    )
    RETURNING * INTO v_inserted;

    INSERT INTO ledger.audit_logs (
        merchant_id,
        id,
        account_id,
        transaction_id,
        action_type,
        summary,
        previous_amount_paise,
        new_amount_paise,
        timestamp_epoch_ms,
        sync_seq
    )
    VALUES (
        v_merchant_id,
        v_clean_audit_id,
        v_clean_acc_id,
        v_clean_id,
        'CREATED',
        v_clean_audit_summary,
        NULL,
        p_amount_paise,
        p_created_at_epoch_ms,
        v_next_seq
    );

    RETURN QUERY
    SELECT
        v_inserted.id,
        v_inserted.idempotency_key,
        v_inserted.server_receipt_id,
        (pg_catalog.floor(EXTRACT(EPOCH FROM v_inserted.server_updated_at) * 1000))::bigint,
        false,
        v_inserted.sync_seq;
END;
$$;

REVOKE ALL ON FUNCTION public.rpc_sync_record_transaction(
    text, text, text, text, bigint, text, bigint, bigint, boolean, text, text
) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.rpc_sync_record_transaction(
    text, text, text, text, bigint, text, bigint, bigint, boolean, text, text
) TO authenticated;

-- 6.4 Sync Audit Correction (Race-Proof, Rejects Correcting Corrections, Atomic Pair)
CREATE OR REPLACE FUNCTION public.rpc_sync_record_correction(
    p_correction_id text,
    p_original_transaction_id text,
    p_account_id text,
    p_idempotency_key text,
    p_new_type text,
    p_new_amount_paise bigint,
    p_new_item_description text,
    p_correction_reason text,
    p_transaction_date_epoch_ms bigint,
    p_created_at_epoch_ms bigint,
    p_is_backdated boolean,
    p_audit_log_id text,
    p_audit_summary text
)
RETURNS TABLE (
    entity_id text,
    idempotency_key text,
    server_receipt_id uuid,
    server_timestamp_epoch_ms bigint,
    was_duplicate boolean,
    sync_seq bigint
)
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
DECLARE
    v_uid uuid;
    v_merchant_id uuid;
    v_existing ledger.ledger_transactions%ROWTYPE;
    v_orig ledger.ledger_transactions%ROWTYPE;
    v_existing_corr_id text;
    v_account_type text;
    v_next_seq bigint;
    v_inserted ledger.ledger_transactions%ROWTYPE;
    v_clean_corr_id text;
    v_clean_orig_id text;
    v_clean_acc_id text;
    v_clean_idem text;
    v_clean_desc text;
    v_clean_reason text;
    v_clean_audit_id text;
    v_clean_audit_summary text;
    v_clean_is_backdated boolean;
BEGIN
    SET LOCAL lock_timeout = '5s';

    v_uid := auth.uid();
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED' USING ERRCODE = '28000';
    END IF;

    SELECT m.id
      INTO v_merchant_id
      FROM ledger.merchants m
     WHERE m.auth_user_id = v_uid
       AND m.account_status = 'ACTIVE';

    IF NOT FOUND THEN
        RAISE EXCEPTION 'ACTIVE_MERCHANT_NOT_FOUND' USING ERRCODE = '28000';
    END IF;

    v_clean_corr_id := pg_catalog.btrim(COALESCE(p_correction_id, ''));
    v_clean_orig_id := pg_catalog.btrim(COALESCE(p_original_transaction_id, ''));
    v_clean_acc_id := pg_catalog.btrim(COALESCE(p_account_id, ''));
    v_clean_idem := pg_catalog.btrim(COALESCE(p_idempotency_key, ''));
    v_clean_desc := pg_catalog.btrim(COALESCE(p_new_item_description, ''));
    v_clean_reason := pg_catalog.btrim(COALESCE(p_correction_reason, ''));
    v_clean_audit_id := pg_catalog.btrim(COALESCE(p_audit_log_id, ''));
    v_clean_audit_summary := pg_catalog.btrim(COALESCE(p_audit_summary, ''));
    v_clean_is_backdated := COALESCE(p_is_backdated, false);

    IF v_clean_corr_id = '' OR v_clean_orig_id = '' OR v_clean_acc_id = ''
        OR v_clean_idem = '' OR v_clean_desc = '' OR v_clean_reason = ''
        OR v_clean_audit_id = '' OR v_clean_audit_summary = '' THEN
        RAISE EXCEPTION 'INVALID_CORRECTION_PARAMETERS' USING ERRCODE = '22023';
    END IF;

    IF v_clean_corr_id = v_clean_orig_id THEN
        RAISE EXCEPTION 'SELF_CORRECTION_FORBIDDEN' USING ERRCODE = '22023';
    END IF;

    -- Fast-path idempotency check (complete normalized immutable correction + audit payload comparison).
    SELECT *
      INTO v_existing
      FROM ledger.ledger_transactions t
     WHERE t.merchant_id = v_merchant_id
       AND t.idempotency_key = v_clean_idem;

    IF FOUND THEN
        IF v_existing.id IS DISTINCT FROM v_clean_corr_id
            OR v_existing.account_id IS DISTINCT FROM v_clean_acc_id
            OR v_existing.corrects_transaction_id IS DISTINCT FROM v_clean_orig_id
            OR v_existing.type IS DISTINCT FROM p_new_type
            OR v_existing.amount_paise IS DISTINCT FROM p_new_amount_paise
            OR v_existing.item_description IS DISTINCT FROM v_clean_desc
            OR v_existing.correction_reason IS DISTINCT FROM v_clean_reason
            OR v_existing.transaction_date_epoch_ms IS DISTINCT FROM p_transaction_date_epoch_ms
            OR v_existing.created_at_epoch_ms IS DISTINCT FROM p_created_at_epoch_ms
            OR v_existing.is_backdated IS DISTINCT FROM v_clean_is_backdated
            OR NOT EXISTS (
                SELECT 1
                  FROM ledger.audit_logs a
                  JOIN ledger.ledger_transactions o
                    ON o.merchant_id = a.merchant_id
                   AND o.id = v_existing.corrects_transaction_id
                 WHERE a.merchant_id = v_merchant_id
                   AND a.id = v_clean_audit_id
                   AND a.account_id = v_clean_acc_id
                   AND a.transaction_id = v_existing.id
                   AND a.action_type = 'CORRECTED'
                   AND a.summary = v_clean_audit_summary
                   AND a.previous_amount_paise = o.amount_paise
                   AND a.new_amount_paise = p_new_amount_paise
                   AND a.timestamp_epoch_ms = p_created_at_epoch_ms
            ) THEN
            RAISE EXCEPTION 'IDEMPOTENCY_KEY_REUSE_MISMATCH' USING ERRCODE = '40903';
        END IF;
        RETURN QUERY
        SELECT
            v_existing.id,
            v_existing.idempotency_key,
            v_existing.server_receipt_id,
            (pg_catalog.floor(EXTRACT(EPOCH FROM v_existing.server_updated_at) * 1000))::bigint,
            true,
            v_existing.sync_seq;
        RETURN;
    END IF;

    -- Deterministic lock order #1: lock merchant row FOR UPDATE.
    PERFORM 1
      FROM ledger.merchants m
     WHERE m.id = v_merchant_id
       AND m.auth_user_id = v_uid
       AND m.account_status = 'ACTIVE'
       FOR UPDATE;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'ACTIVE_MERCHANT_NOT_FOUND' USING ERRCODE = '28000';
    END IF;

    -- Re-check idempotency after lock (identical full normalized correction + audit payload check).
    SELECT *
      INTO v_existing
      FROM ledger.ledger_transactions t
     WHERE t.merchant_id = v_merchant_id
       AND t.idempotency_key = v_clean_idem;

    IF FOUND THEN
        IF v_existing.id IS DISTINCT FROM v_clean_corr_id
            OR v_existing.account_id IS DISTINCT FROM v_clean_acc_id
            OR v_existing.corrects_transaction_id IS DISTINCT FROM v_clean_orig_id
            OR v_existing.type IS DISTINCT FROM p_new_type
            OR v_existing.amount_paise IS DISTINCT FROM p_new_amount_paise
            OR v_existing.item_description IS DISTINCT FROM v_clean_desc
            OR v_existing.correction_reason IS DISTINCT FROM v_clean_reason
            OR v_existing.transaction_date_epoch_ms IS DISTINCT FROM p_transaction_date_epoch_ms
            OR v_existing.created_at_epoch_ms IS DISTINCT FROM p_created_at_epoch_ms
            OR v_existing.is_backdated IS DISTINCT FROM v_clean_is_backdated
            OR NOT EXISTS (
                SELECT 1
                  FROM ledger.audit_logs a
                  JOIN ledger.ledger_transactions o
                    ON o.merchant_id = a.merchant_id
                   AND o.id = v_existing.corrects_transaction_id
                 WHERE a.merchant_id = v_merchant_id
                   AND a.id = v_clean_audit_id
                   AND a.account_id = v_clean_acc_id
                   AND a.transaction_id = v_existing.id
                   AND a.action_type = 'CORRECTED'
                   AND a.summary = v_clean_audit_summary
                   AND a.previous_amount_paise = o.amount_paise
                   AND a.new_amount_paise = p_new_amount_paise
                   AND a.timestamp_epoch_ms = p_created_at_epoch_ms
            ) THEN
            RAISE EXCEPTION 'IDEMPOTENCY_KEY_REUSE_MISMATCH' USING ERRCODE = '40903';
        END IF;
        RETURN QUERY
        SELECT
            v_existing.id,
            v_existing.idempotency_key,
            v_existing.server_receipt_id,
            (pg_catalog.floor(EXTRACT(EPOCH FROM v_existing.server_updated_at) * 1000))::bigint,
            true,
            v_existing.sync_seq;
        RETURN;
    END IF;

    -- Load original transaction via SELECT RLS so we return exact conflict codes.
    SELECT *
      INTO v_orig
      FROM ledger.ledger_transactions t
     WHERE t.merchant_id = v_merchant_id
       AND t.id = v_clean_orig_id;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'ORIGINAL_TRANSACTION_NOT_FOUND' USING ERRCODE = 'P0002';
    END IF;

    IF v_orig.account_id <> v_clean_acc_id THEN
        RAISE EXCEPTION 'INVALID_ACCOUNT_MISMATCH' USING ERRCODE = '22023';
    END IF;

    IF v_orig.corrects_transaction_id IS NOT NULL THEN
        RAISE EXCEPTION 'CONFLICT_CANNOT_CORRECT_CORRECTION' USING ERRCODE = '40902';
    END IF;

    IF v_orig.is_reversed_by_correction THEN
        SELECT c.id
          INTO v_existing_corr_id
          FROM ledger.ledger_transactions c
         WHERE c.merchant_id = v_merchant_id
           AND c.corrects_transaction_id = v_clean_orig_id
         LIMIT 1;
        RAISE EXCEPTION 'CONFLICT_ALREADY_CORRECTED'
            USING ERRCODE = '40901',
                  DETAIL = COALESCE(v_existing_corr_id, '');
    END IF;

    -- Deterministic lock order #2: lock original transaction row FOR UPDATE (also evaluates UPDATE RLS).
    PERFORM 1
      FROM ledger.ledger_transactions t
     WHERE t.merchant_id = v_merchant_id
       AND t.id = v_clean_orig_id
       FOR UPDATE;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'CONFLICT_ALREADY_CORRECTED' USING ERRCODE = '40901';
    END IF;

    -- Verify owning account and transaction type compatibility.
    SELECT a.account_type
      INTO v_account_type
      FROM ledger.ledger_accounts a
     WHERE a.merchant_id = v_merchant_id
       AND a.id = v_clean_acc_id;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'ACCOUNT_NOT_FOUND' USING ERRCODE = 'P0002';
    END IF;

    IF p_new_amount_paise IS NULL OR p_new_amount_paise < 1 OR p_new_amount_paise > 1000000000 THEN
        RAISE EXCEPTION 'INVALID_AMOUNT_PAISE' USING ERRCODE = '22023';
    END IF;

    IF p_new_type IS NULL
        OR (v_account_type = 'CUSTOMER' AND p_new_type NOT IN ('CREDIT_GIVEN', 'PAYMENT_RECEIVED'))
        OR (v_account_type = 'SUPPLIER' AND p_new_type NOT IN ('SUPPLIER_PURCHASE', 'SUPPLIER_PAYMENT')) THEN
        RAISE EXCEPTION 'INVALID_TRANSACTION_TYPE_FOR_ACCOUNT' USING ERRCODE = '22023';
    END IF;

    IF p_transaction_date_epoch_ms IS DISTINCT FROM v_orig.transaction_date_epoch_ms
        OR v_clean_is_backdated IS DISTINCT FROM v_orig.is_backdated
        OR p_created_at_epoch_ms IS NULL
        OR p_created_at_epoch_ms < v_orig.created_at_epoch_ms THEN
        RAISE EXCEPTION 'INVALID_CORRECTION_RELATIONSHIP' USING ERRCODE = '22023';
    END IF;

    IF EXISTS (
        SELECT 1
        FROM ledger.ledger_transactions t
        WHERE t.merchant_id = v_merchant_id
          AND t.id = v_clean_corr_id
    ) THEN
        RAISE EXCEPTION 'TRANSACTION_ID_ALREADY_EXISTS' USING ERRCODE = '40903';
    END IF;

    -- Advance commit-ordered per-merchant sync_seq bound to current xid.
    UPDATE ledger.merchants m
       SET last_sync_seq = m.last_sync_seq + 1,
           last_sync_xid = pg_catalog.pg_current_xact_id()
     WHERE m.id = v_merchant_id
       AND m.auth_user_id = v_uid
       AND m.account_status = 'ACTIVE'
    RETURNING m.last_sync_seq INTO v_next_seq;

    -- 1. Atomically reverse original transaction (also bumps its sync_seq for pullers).
    UPDATE ledger.ledger_transactions t
       SET is_reversed_by_correction = true,
           sync_seq = v_next_seq,
           server_updated_at = pg_catalog.now()
     WHERE t.merchant_id = v_merchant_id
       AND t.id = v_clean_orig_id
       AND t.is_reversed_by_correction = false
       AND t.corrects_transaction_id IS NULL;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'CONFLICT_ALREADY_CORRECTED' USING ERRCODE = '40901';
    END IF;

    -- 2. Insert linked correction transaction (guarded by partial unique index).
    INSERT INTO ledger.ledger_transactions (
        merchant_id,
        id,
        account_id,
        idempotency_key,
        type,
        amount_paise,
        item_description,
        transaction_date_epoch_ms,
        created_at_epoch_ms,
        is_backdated,
        corrects_transaction_id,
        correction_reason,
        is_reversed_by_correction,
        sync_seq
    )
    VALUES (
        v_merchant_id,
        v_clean_corr_id,
        v_clean_acc_id,
        v_clean_idem,
        p_new_type,
        p_new_amount_paise,
        v_clean_desc,
        p_transaction_date_epoch_ms,
        p_created_at_epoch_ms,
        v_clean_is_backdated,
        v_clean_orig_id,
        v_clean_reason,
        false,
        v_next_seq
    )
    RETURNING * INTO v_inserted;

    -- 3. Insert CORRECTED audit log entry.
    INSERT INTO ledger.audit_logs (
        merchant_id,
        id,
        account_id,
        transaction_id,
        action_type,
        summary,
        previous_amount_paise,
        new_amount_paise,
        timestamp_epoch_ms,
        sync_seq
    )
    VALUES (
        v_merchant_id,
        v_clean_audit_id,
        v_clean_acc_id,
        v_clean_corr_id,
        'CORRECTED',
        v_clean_audit_summary,
        v_orig.amount_paise,
        p_new_amount_paise,
        p_created_at_epoch_ms,
        v_next_seq
    );

    RETURN QUERY
    SELECT
        v_inserted.id,
        v_inserted.idempotency_key,
        v_inserted.server_receipt_id,
        (pg_catalog.floor(EXTRACT(EPOCH FROM v_inserted.server_updated_at) * 1000))::bigint,
        false,
        v_inserted.sync_seq;
END;
$$;

REVOKE ALL ON FUNCTION public.rpc_sync_record_correction(
    text, text, text, text, text, bigint, text, text, bigint, bigint, boolean, text, text
) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.rpc_sync_record_correction(
    text, text, text, text, text, bigint, text, text, bigint, bigint, boolean, text, text
) TO authenticated;

-- 6.5 Lossless Commit-Ordered Pull RPCs: Accounts, Transactions, Audit Logs
CREATE OR REPLACE FUNCTION public.rpc_pull_accounts(
    p_cursor_seq bigint DEFAULT 0,
    p_cursor_id text DEFAULT '',
    p_upper_bound_seq bigint DEFAULT NULL,
    p_page_size integer DEFAULT 200
)
RETURNS TABLE (
    id text,
    idempotency_key text,
    page_number integer,
    name text,
    account_type text,
    opening_balance_paise bigint,
    village_or_notes text,
    created_at_epoch_ms bigint,
    updated_at_epoch_ms bigint,
    sync_seq bigint,
    server_receipt_id uuid,
    upper_bound_seq bigint
)
LANGUAGE plpgsql
STABLE
SECURITY INVOKER
SET search_path = ''
AS $$
DECLARE
    v_uid uuid;
    v_merchant_id uuid;
    v_last_seq bigint;
    v_upper bigint;
    v_limit integer;
    v_cursor_seq bigint;
    v_cursor_id text;
BEGIN
    v_uid := auth.uid();
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED' USING ERRCODE = '28000';
    END IF;

    SELECT m.id, m.last_sync_seq
      INTO v_merchant_id, v_last_seq
      FROM ledger.merchants m
     WHERE m.auth_user_id = v_uid
       AND m.account_status = 'ACTIVE';

    IF NOT FOUND THEN
        RAISE EXCEPTION 'ACTIVE_MERCHANT_NOT_FOUND' USING ERRCODE = '28000';
    END IF;

    v_upper := LEAST(GREATEST(COALESCE(p_upper_bound_seq, v_last_seq), 0), v_last_seq);
    v_limit := LEAST(GREATEST(COALESCE(p_page_size, 200), 1), 500);
    v_cursor_seq := COALESCE(p_cursor_seq, 0);
    v_cursor_id := COALESCE(p_cursor_id, '');

    RETURN QUERY
    SELECT
        a.id,
        a.idempotency_key,
        a.page_number,
        a.name,
        a.account_type,
        a.opening_balance_paise,
        a.village_or_notes,
        a.created_at_epoch_ms,
        a.updated_at_epoch_ms,
        a.sync_seq,
        a.server_receipt_id,
        v_upper
    FROM ledger.ledger_accounts a
    WHERE a.merchant_id = v_merchant_id
      AND a.sync_seq <= v_upper
      AND (a.sync_seq, a.id) > (v_cursor_seq, v_cursor_id)
    ORDER BY a.sync_seq ASC, a.id ASC
    LIMIT v_limit;
END;
$$;

REVOKE ALL ON FUNCTION public.rpc_pull_accounts(bigint, text, bigint, integer)
    FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.rpc_pull_accounts(bigint, text, bigint, integer)
    TO authenticated;

CREATE OR REPLACE FUNCTION public.rpc_pull_transactions(
    p_cursor_seq bigint DEFAULT 0,
    p_cursor_id text DEFAULT '',
    p_upper_bound_seq bigint DEFAULT NULL,
    p_page_size integer DEFAULT 200
)
RETURNS TABLE (
    id text,
    account_id text,
    idempotency_key text,
    type text,
    amount_paise bigint,
    item_description text,
    transaction_date_epoch_ms bigint,
    created_at_epoch_ms bigint,
    is_backdated boolean,
    corrects_transaction_id text,
    correction_reason text,
    is_reversed_by_correction boolean,
    sync_seq bigint,
    server_receipt_id uuid,
    upper_bound_seq bigint
)
LANGUAGE plpgsql
STABLE
SECURITY INVOKER
SET search_path = ''
AS $$
DECLARE
    v_uid uuid;
    v_merchant_id uuid;
    v_last_seq bigint;
    v_upper bigint;
    v_limit integer;
    v_cursor_seq bigint;
    v_cursor_id text;
BEGIN
    v_uid := auth.uid();
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED' USING ERRCODE = '28000';
    END IF;

    SELECT m.id, m.last_sync_seq
      INTO v_merchant_id, v_last_seq
      FROM ledger.merchants m
     WHERE m.auth_user_id = v_uid
       AND m.account_status = 'ACTIVE';

    IF NOT FOUND THEN
        RAISE EXCEPTION 'ACTIVE_MERCHANT_NOT_FOUND' USING ERRCODE = '28000';
    END IF;

    v_upper := LEAST(GREATEST(COALESCE(p_upper_bound_seq, v_last_seq), 0), v_last_seq);
    v_limit := LEAST(GREATEST(COALESCE(p_page_size, 200), 1), 500);
    v_cursor_seq := COALESCE(p_cursor_seq, 0);
    v_cursor_id := COALESCE(p_cursor_id, '');

    RETURN QUERY
    SELECT
        t.id,
        t.account_id,
        t.idempotency_key,
        t.type,
        t.amount_paise,
        t.item_description,
        t.transaction_date_epoch_ms,
        t.created_at_epoch_ms,
        t.is_backdated,
        t.corrects_transaction_id,
        t.correction_reason,
        t.is_reversed_by_correction,
        t.sync_seq,
        t.server_receipt_id,
        v_upper
    FROM ledger.ledger_transactions t
    WHERE t.merchant_id = v_merchant_id
      AND t.sync_seq <= v_upper
      AND (t.sync_seq, t.id) > (v_cursor_seq, v_cursor_id)
    ORDER BY t.sync_seq ASC, t.id ASC
    LIMIT v_limit;
END;
$$;

REVOKE ALL ON FUNCTION public.rpc_pull_transactions(bigint, text, bigint, integer)
    FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.rpc_pull_transactions(bigint, text, bigint, integer)
    TO authenticated;

CREATE OR REPLACE FUNCTION public.rpc_pull_audit_logs(
    p_cursor_seq bigint DEFAULT 0,
    p_cursor_id text DEFAULT '',
    p_upper_bound_seq bigint DEFAULT NULL,
    p_page_size integer DEFAULT 200
)
RETURNS TABLE (
    id text,
    account_id text,
    transaction_id text,
    action_type text,
    summary text,
    previous_amount_paise bigint,
    new_amount_paise bigint,
    timestamp_epoch_ms bigint,
    sync_seq bigint,
    upper_bound_seq bigint
)
LANGUAGE plpgsql
STABLE
SECURITY INVOKER
SET search_path = ''
AS $$
DECLARE
    v_uid uuid;
    v_merchant_id uuid;
    v_last_seq bigint;
    v_upper bigint;
    v_limit integer;
    v_cursor_seq bigint;
    v_cursor_id text;
BEGIN
    v_uid := auth.uid();
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED' USING ERRCODE = '28000';
    END IF;

    SELECT m.id, m.last_sync_seq
      INTO v_merchant_id, v_last_seq
      FROM ledger.merchants m
     WHERE m.auth_user_id = v_uid
       AND m.account_status = 'ACTIVE';

    IF NOT FOUND THEN
        RAISE EXCEPTION 'ACTIVE_MERCHANT_NOT_FOUND' USING ERRCODE = '28000';
    END IF;

    v_upper := LEAST(GREATEST(COALESCE(p_upper_bound_seq, v_last_seq), 0), v_last_seq);
    v_limit := LEAST(GREATEST(COALESCE(p_page_size, 200), 1), 500);
    v_cursor_seq := COALESCE(p_cursor_seq, 0);
    v_cursor_id := COALESCE(p_cursor_id, '');

    RETURN QUERY
    SELECT
        a.id,
        a.account_id,
        a.transaction_id,
        a.action_type,
        a.summary,
        a.previous_amount_paise,
        a.new_amount_paise,
        a.timestamp_epoch_ms,
        a.sync_seq,
        v_upper
    FROM ledger.audit_logs a
    WHERE a.merchant_id = v_merchant_id
      AND a.sync_seq <= v_upper
      AND (a.sync_seq, a.id) > (v_cursor_seq, v_cursor_id)
    ORDER BY a.sync_seq ASC, a.id ASC
    LIMIT v_limit;
END;
$$;

REVOKE ALL ON FUNCTION public.rpc_pull_audit_logs(bigint, text, bigint, integer)
    FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.rpc_pull_audit_logs(bigint, text, bigint, integer)
    TO authenticated;

-- 6.6 Safe Deletion Request & Cancellation RPCs (30-Day Grace Window, Never Cascade-Deletes)
CREATE OR REPLACE FUNCTION public.rpc_request_account_deletion()
RETURNS TABLE (
    merchant_id uuid,
    account_status text,
    deletion_requested_at timestamptz,
    retention_until timestamptz
)
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
DECLARE
    v_uid uuid;
    v_updated ledger.merchants%ROWTYPE;
BEGIN
    SET LOCAL lock_timeout = '5s';

    v_uid := auth.uid();
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED' USING ERRCODE = '28000';
    END IF;

    UPDATE ledger.merchants m
       SET account_status = 'PENDING_DELETION'
     WHERE m.auth_user_id = v_uid
       AND m.account_status = 'ACTIVE'
    RETURNING * INTO v_updated;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'ACTIVE_MERCHANT_NOT_FOUND' USING ERRCODE = 'P0002';
    END IF;

    RETURN QUERY
    SELECT
        v_updated.id,
        v_updated.account_status,
        v_updated.deletion_requested_at,
        v_updated.retention_until;
END;
$$;

REVOKE ALL ON FUNCTION public.rpc_request_account_deletion() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.rpc_request_account_deletion() TO authenticated;

CREATE OR REPLACE FUNCTION public.rpc_cancel_account_deletion()
RETURNS TABLE (
    merchant_id uuid,
    account_status text
)
LANGUAGE plpgsql
SECURITY INVOKER
SET search_path = ''
AS $$
DECLARE
    v_uid uuid;
    v_updated ledger.merchants%ROWTYPE;
BEGIN
    SET LOCAL lock_timeout = '5s';

    v_uid := auth.uid();
    IF v_uid IS NULL THEN
        RAISE EXCEPTION 'UNAUTHENTICATED' USING ERRCODE = '28000';
    END IF;

    UPDATE ledger.merchants m
       SET account_status = 'ACTIVE'
     WHERE m.auth_user_id = v_uid
       AND m.account_status = 'PENDING_DELETION'
    RETURNING * INTO v_updated;

    IF NOT FOUND THEN
        RAISE EXCEPTION 'PENDING_DELETION_MERCHANT_NOT_FOUND' USING ERRCODE = 'P0002';
    END IF;

    RETURN QUERY
    SELECT
        v_updated.id,
        v_updated.account_status;
END;
$$;

REVOKE ALL ON FUNCTION public.rpc_cancel_account_deletion() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.rpc_cancel_account_deletion() TO authenticated;

COMMIT;
