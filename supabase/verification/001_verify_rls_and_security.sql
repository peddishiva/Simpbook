-- ============================================================================
-- Simpbook Phase 3A — RLS, Privilege & Financial Integrity Verification Script
-- Target Migration: supabase/migrations/20261205000100_simpbook_cloud_sync.sql
--
-- How to run:
--   1. Apply `supabase/migrations/20261205000100_simpbook_cloud_sync.sql` first.
--   2. Run this entire script in the Supabase SQL Editor (postgres role) or via
--      `psql` against your dedicated Simpbook Supabase database.
--   3. All synthetic auth users and ledger rows run inside `BEGIN; ... ROLLBACK;`
--      so NO test data is persisted after verification completes.
--   4. Every assertion raises an exception on failure. If the script finishes with:
--        NOTICE:  ALL SIMPBOOK PHASE 3A SECURITY & RLS CHECKS PASSED (18/18 groups)
--      then all schema, ACL, RLS, trigger, RPC, and retention checks succeeded.
-- ============================================================================

BEGIN;

-- ============================================================================
-- PART 1: Catalog & ACL Checks (Runs as `postgres`)
--   Uses `pg_catalog.aclexplode(COALESCE(..., pg_catalog.acldefault(...)))`
--   with `grantee = 0::oid` for `PUBLIC` (never `has_*_privilege('public', ...)`
--   which errors with `role "public" does not exist`).
-- ============================================================================
DO $$
DECLARE
    v_tbl text;
    v_reloid oid;
    v_relowner oid;
    v_relacl aclitem[];
    v_rls boolean;
    v_force_rls boolean;
    v_nspowner oid;
    v_nspacl aclitem[];
    v_fn record;
    v_cnt integer;
BEGIN
    -- Check 1: All 4 base tables exist in non-exposed `ledger` schema with ENABLE + FORCE RLS.
    FOREACH v_tbl IN ARRAY ARRAY[
        'merchants',
        'ledger_accounts',
        'ledger_transactions',
        'audit_logs'
    ] LOOP
        SELECT c.oid, c.relowner, c.relacl, c.relrowsecurity, c.relforcerowsecurity
          INTO v_reloid, v_relowner, v_relacl, v_rls, v_force_rls
          FROM pg_catalog.pg_class c
          JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
         WHERE n.nspname = 'ledger'
           AND c.relname = v_tbl
           AND c.relkind = 'r';

        IF NOT FOUND THEN
            RAISE EXCEPTION 'FAIL [1]: Table ledger.% does not exist.', v_tbl;
        END IF;

        IF NOT v_rls OR NOT v_force_rls THEN
            RAISE EXCEPTION 'FAIL [1]: Table ledger.% missing ENABLE/FORCE RLS (rls=%, force=%).',
                v_tbl, v_rls, v_force_rls;
        END IF;

        -- Check 2: `anon` and `PUBLIC` (grantee OID 0 in ACL) have ZERO privileges on ledger tables;
        --          `authenticated` has ZERO DELETE.
        IF pg_catalog.has_table_privilege('anon', v_reloid, 'SELECT')
            OR pg_catalog.has_table_privilege('anon', v_reloid, 'INSERT')
            OR pg_catalog.has_table_privilege('anon', v_reloid, 'UPDATE')
            OR pg_catalog.has_table_privilege('anon', v_reloid, 'DELETE')
            OR pg_catalog.has_table_privilege('anon', v_reloid, 'TRUNCATE') THEN
            RAISE EXCEPTION 'FAIL [2]: anon has unexpected privilege on ledger.%.', v_tbl;
        END IF;

        IF EXISTS (
            SELECT 1
              FROM pg_catalog.aclexplode(
                       COALESCE(v_relacl, pg_catalog.acldefault('r', v_relowner))
                   ) a
             WHERE a.grantee = 0::oid
        ) THEN
            RAISE EXCEPTION 'FAIL [2]: PUBLIC has unexpected ACL privilege on ledger.%.', v_tbl;
        END IF;

        IF pg_catalog.has_table_privilege('authenticated', v_reloid, 'DELETE')
            OR pg_catalog.has_table_privilege('authenticated', v_reloid, 'TRUNCATE') THEN
            RAISE EXCEPTION 'FAIL [2]: authenticated unexpectedly has DELETE/TRUNCATE on ledger.%.', v_tbl;
        END IF;
    END LOOP;

    -- Check 3: `authenticated` has NO UPDATE on append-only tables (`ledger_accounts`, `audit_logs`).
    IF pg_catalog.has_table_privilege('authenticated', 'ledger.ledger_accounts', 'UPDATE') THEN
        RAISE EXCEPTION 'FAIL [3]: authenticated must NOT have UPDATE on ledger.ledger_accounts.';
    END IF;
    IF pg_catalog.has_table_privilege('authenticated', 'ledger.audit_logs', 'UPDATE') THEN
        RAISE EXCEPTION 'FAIL [3]: authenticated must NOT have UPDATE on ledger.audit_logs.';
    END IF;

    -- Check 4: `anon` and `PUBLIC` (grantee OID 0) have ZERO privileges on schema `ledger`;
    --          `authenticated` has USAGE only (no CREATE).
    SELECT n.nspowner, n.nspacl
      INTO v_nspowner, v_nspacl
      FROM pg_catalog.pg_namespace n
     WHERE n.nspname = 'ledger';

    IF NOT FOUND THEN
        RAISE EXCEPTION 'FAIL [4]: Schema ledger does not exist.';
    END IF;

    IF pg_catalog.has_schema_privilege('anon', 'ledger', 'USAGE')
        OR pg_catalog.has_schema_privilege('anon', 'ledger', 'CREATE')
        OR pg_catalog.has_schema_privilege('authenticated', 'ledger', 'CREATE')
        OR NOT pg_catalog.has_schema_privilege('authenticated', 'ledger', 'USAGE') THEN
        RAISE EXCEPTION 'FAIL [4]: Schema ledger role privileges are misconfigured.';
    END IF;

    IF EXISTS (
        SELECT 1
          FROM pg_catalog.aclexplode(
                   COALESCE(v_nspacl, pg_catalog.acldefault('n', v_nspowner))
               ) a
         WHERE a.grantee = 0::oid
    ) THEN
        RAISE EXCEPTION 'FAIL [4]: PUBLIC has unexpected ACL privilege on schema ledger.';
    END IF;

    -- Check 5: All 9 public RPCs + `ledger.active_merchant_owns` exist, are SECURITY INVOKER
    --          (`prosecdef = false`), pin `SET search_path = ''`, revoke PUBLIC/anon EXECUTE
    --          (verified via `aclexplode(COALESCE(proacl, acldefault('f', proowner)))`),
    --          and grant EXECUTE to `authenticated`.
    --          Also verify all 11 `ledger.trg_*` trigger functions revoke PUBLIC/anon/authenticated.
    SELECT pg_catalog.count(*)
      INTO v_cnt
      FROM pg_catalog.pg_proc p
      JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
     WHERE n.nspname = 'public'
       AND p.proname IN (
           'rpc_bootstrap_merchant',
           'rpc_sync_create_account',
           'rpc_sync_record_transaction',
           'rpc_sync_record_correction',
           'rpc_pull_accounts',
           'rpc_pull_transactions',
           'rpc_pull_audit_logs',
           'rpc_request_account_deletion',
           'rpc_cancel_account_deletion'
       );

    IF v_cnt <> 9 THEN
        RAISE EXCEPTION 'FAIL [5]: Expected 9 public Simpbook RPCs, found %.', v_cnt;
    END IF;

    FOR v_fn IN
        SELECT p.oid,
               n.nspname || '.' || p.proname AS full_name,
               p.proowner,
               p.proacl,
               p.prosecdef,
               p.proconfig,
               (n.nspname = 'ledger' AND p.proname LIKE 'trg\_%') AS is_trigger_fn
          FROM pg_catalog.pg_proc p
          JOIN pg_catalog.pg_namespace n ON n.oid = p.pronamespace
         WHERE (
             n.nspname = 'public'
             AND p.proname IN (
                 'rpc_bootstrap_merchant',
                 'rpc_sync_create_account',
                 'rpc_sync_record_transaction',
                 'rpc_sync_record_correction',
                 'rpc_pull_accounts',
                 'rpc_pull_transactions',
                 'rpc_pull_audit_logs',
                 'rpc_request_account_deletion',
                 'rpc_cancel_account_deletion'
             )
         )
         OR (
             n.nspname = 'ledger'
             AND (p.proname = 'active_merchant_owns' OR p.proname LIKE 'trg\_%')
         )
    LOOP
        IF v_fn.prosecdef THEN
            RAISE EXCEPTION 'FAIL [5]: Function % must be SECURITY INVOKER, found SECURITY DEFINER.',
                v_fn.full_name;
        END IF;

        IF v_fn.proconfig IS NULL
            OR NOT (
                'search_path=""' = ANY(v_fn.proconfig)
                OR 'search_path=' = ANY(v_fn.proconfig)
            ) THEN
            RAISE EXCEPTION 'FAIL [5]: Function % must pin SET search_path = '''' (got %).',
                v_fn.full_name, v_fn.proconfig;
        END IF;

        -- Default function ACL grants EXECUTE to PUBLIC if proacl IS NULL, so COALESCE with acldefault('f', owner).
        IF EXISTS (
            SELECT 1
              FROM pg_catalog.aclexplode(
                       COALESCE(v_fn.proacl, pg_catalog.acldefault('f', v_fn.proowner))
                   ) a
             WHERE a.grantee = 0::oid
        ) THEN
            RAISE EXCEPTION 'FAIL [5]: PUBLIC must NOT have EXECUTE on %.', v_fn.full_name;
        END IF;

        IF pg_catalog.has_function_privilege('anon', v_fn.oid, 'EXECUTE') THEN
            RAISE EXCEPTION 'FAIL [5]: anon must NOT have EXECUTE on %.', v_fn.full_name;
        END IF;

        IF v_fn.is_trigger_fn THEN
            IF pg_catalog.has_function_privilege('authenticated', v_fn.oid, 'EXECUTE') THEN
                RAISE EXCEPTION 'FAIL [5]: authenticated must NOT have EXECUTE on trigger function %.',
                    v_fn.full_name;
            END IF;
        ELSE
            IF NOT pg_catalog.has_function_privilege('authenticated', v_fn.oid, 'EXECUTE') THEN
                RAISE EXCEPTION 'FAIL [5]: authenticated missing EXECUTE on %.', v_fn.full_name;
            END IF;
        END IF;
    END LOOP;

    -- Check 6: Data minimization — `phone_number` and `voice_transcript` do NOT exist in `ledger`.
    SELECT pg_catalog.count(*)
      INTO v_cnt
      FROM pg_catalog.pg_attribute a
      JOIN pg_catalog.pg_class c ON c.oid = a.attrelid
      JOIN pg_catalog.pg_namespace n ON n.oid = c.relnamespace
     WHERE n.nspname = 'ledger'
       AND c.relkind = 'r'
       AND a.attnum > 0
       AND NOT a.attisdropped
       AND a.attname IN ('phone_number', 'voice_transcript');

    IF v_cnt <> 0 THEN
        RAISE EXCEPTION 'FAIL [6]: Sensitive columns phone_number/voice_transcript must not exist in ledger.';
    END IF;

    RAISE NOTICE 'PASS [1-6]: Catalog, schema, FORCE RLS, PUBLIC/anon/authenticated ACLs, SECURITY INVOKER, and data minimization verified.';
END $$;

-- ============================================================================
-- PART 2: Seed Synthetic Auth Users as `postgres` (Rolled Back at End of Script)
-- ============================================================================
DO $$
DECLARE
    v_u1 uuid := '11111111-1111-4111-8111-111111111111';
    v_u2 uuid := '22222222-2222-4222-8222-222222222222';
    v_u3 uuid := '33333333-3333-4333-8333-333333333333';
    v_instance_id uuid := '00000000-0000-0000-0000-000000000000';
BEGIN
    INSERT INTO auth.users (
        id,
        instance_id,
        aud,
        role,
        email,
        encrypted_password,
        email_confirmed_at,
        raw_app_meta_data,
        raw_user_meta_data,
        created_at,
        updated_at
    ) VALUES
        (v_u1, v_instance_id, 'authenticated', 'authenticated',
         'merchant1.verify@simpbook.invalid', '', pg_catalog.now(),
         '{"provider":"email","providers":["email"]}'::jsonb, '{}'::jsonb,
         pg_catalog.now(), pg_catalog.now()),
        (v_u2, v_instance_id, 'authenticated', 'authenticated',
         'merchant2.verify@simpbook.invalid', '', pg_catalog.now(),
         '{"provider":"email","providers":["email"]}'::jsonb, '{}'::jsonb,
         pg_catalog.now(), pg_catalog.now()),
        (v_u3, v_instance_id, 'authenticated', 'authenticated',
         'merchant3.verify@simpbook.invalid', '', pg_catalog.now(),
         '{"provider":"email","providers":["email"]}'::jsonb, '{}'::jsonb,
         pg_catalog.now(), pg_catalog.now());
END $$;

-- ============================================================================
-- PART 3A: Verify `anon` Role Is Completely Locked Out (Top-Level Role Switch)
-- ============================================================================
SET LOCAL ROLE anon;

DO $$
DECLARE
    v_blocked boolean;
BEGIN
    -- Check 7: `anon` cannot call RPCs or access `ledger` tables (42501 insufficient_privilege).
    v_blocked := false;
    BEGIN
        PERFORM * FROM public.rpc_bootstrap_merchant('Anon Attempt', 'ENGLISH');
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [7]: anon was able to execute public.rpc_bootstrap_merchant.';
    END IF;

    v_blocked := false;
    BEGIN
        PERFORM 1 FROM ledger.merchants LIMIT 1;
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [7]: anon was able to query ledger.merchants.';
    END IF;

    RAISE NOTICE 'PASS [7]: anon role lock-out verified (42501 on RPCs and ledger schema).';
END $$;

RESET ROLE;

-- ============================================================================
-- PART 3B: Functional, Security, Direct-Bypass & Cross-Tenant Tests as `authenticated`
--   Sets BOTH `request.jwt.claim.sub` / `request.jwt.claim.role` AND `request.jwt.claims`
--   so `auth.uid()` resolves identically across Supabase SQL Editor & PostgREST versions.
-- ============================================================================
SET LOCAL ROLE authenticated;

DO $$
DECLARE
    v_u1 uuid := '11111111-1111-4111-8111-111111111111';
    v_u2 uuid := '22222222-2222-4222-8222-222222222222';
    v_u3 uuid := '33333333-3333-4333-8333-333333333333';
    v_now_ms bigint := (pg_catalog.floor(EXTRACT(EPOCH FROM pg_catalog.now()) * 1000))::bigint;
    v_boot record;
    v_acc1 record;
    v_acc1_dup record;
    v_acc2 record;
    v_tx1 record;
    v_tx1_dup record;
    v_tx2 record;
    v_corr1 record;
    v_corr1_dup record;
    v_del record;
    v_cancel record;
    v_pull_cnt integer;
    v_row_cnt integer;
    v_page1 record;
    v_page2 record;
    v_page3 record;
    v_cursor_seq bigint;
    v_cursor_id text;
    v_upper bigint;
    v_blocked boolean;
    v_errcode text;
    v_detail text;
    v_msg text;
    v_retention timestamptz;
BEGIN
    -- ------------------------------------------------------------------------
    -- Check 8: Missing JWT claims (`auth.uid() IS NULL`) rejected with 28000.
    -- ------------------------------------------------------------------------
    PERFORM pg_catalog.set_config('request.jwt.claim.sub', '', true);
    PERFORM pg_catalog.set_config('request.jwt.claim.role', '', true);
    PERFORM pg_catalog.set_config('request.jwt.claims', '{}', true);

    IF auth.uid() IS NOT NULL THEN
        RAISE EXCEPTION 'FAIL [8]: Expected auth.uid() to be NULL after clearing JWT claims.';
    END IF;

    v_blocked := false;
    BEGIN
        PERFORM * FROM public.rpc_bootstrap_merchant('No Auth Shop', 'ENGLISH');
    EXCEPTION WHEN SQLSTATE '28000' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [8]: Unauthenticated RPC call was not rejected with 28000.';
    END IF;

    -- ------------------------------------------------------------------------
    -- Check 9: Bootstrap U1, U2, U3 (idempotent).
    -- ------------------------------------------------------------------------
    PERFORM pg_catalog.set_config('request.jwt.claim.sub', v_u1::text, true);
    PERFORM pg_catalog.set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM pg_catalog.set_config(
        'request.jwt.claims',
        pg_catalog.json_build_object('sub', v_u1::text, 'role', 'authenticated')::text,
        true
    );

    IF auth.uid() IS DISTINCT FROM v_u1 THEN
        RAISE EXCEPTION 'FAIL [9]: JWT simulation failed; auth.uid() returned % instead of %.',
            auth.uid(), v_u1;
    END IF;

    SELECT * INTO v_boot FROM public.rpc_bootstrap_merchant('Sharma Kirana', 'HINDI');
    IF v_boot.merchant_id <> v_u1 OR v_boot.account_status <> 'ACTIVE' OR v_boot.last_sync_seq <> 0 THEN
        RAISE EXCEPTION 'FAIL [9]: Unexpected bootstrap output for U1: %', v_boot;
    END IF;

    SELECT * INTO v_boot FROM public.rpc_bootstrap_merchant('Sharma Kirana', 'HINDI');
    IF v_boot.merchant_id <> v_u1 THEN
        RAISE EXCEPTION 'FAIL [9]: Bootstrap not idempotent for U1.';
    END IF;

    PERFORM pg_catalog.set_config('request.jwt.claim.sub', v_u2::text, true);
    PERFORM pg_catalog.set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM pg_catalog.set_config(
        'request.jwt.claims',
        pg_catalog.json_build_object('sub', v_u2::text, 'role', 'authenticated')::text,
        true
    );
    PERFORM * FROM public.rpc_bootstrap_merchant('Rao Traders', 'TELUGU');

    PERFORM pg_catalog.set_config('request.jwt.claim.sub', v_u3::text, true);
    PERFORM pg_catalog.set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM pg_catalog.set_config(
        'request.jwt.claims',
        pg_catalog.json_build_object('sub', v_u3::text, 'role', 'authenticated')::text,
        true
    );
    PERFORM * FROM public.rpc_bootstrap_merchant('Fresh Bypass Test Store', 'ENGLISH');

    -- ------------------------------------------------------------------------
    -- Check 10: Direct-table bypass attempts by U3 (fresh merchant, last_sync_seq = 0, last_sync_xid IS NULL).
    -- ------------------------------------------------------------------------
    -- 10a: Direct INSERT into ledger_accounts, ledger_transactions, and audit_logs without RPC fails (42501).
    v_blocked := false;
    BEGIN
        INSERT INTO ledger.ledger_accounts (
            merchant_id, id, idempotency_key, page_number, name, account_type,
            opening_balance_paise, village_or_notes, created_at_epoch_ms, updated_at_epoch_ms, sync_seq
        ) VALUES (
            v_u3, 'acc-direct', 'idem-direct', 1, 'Bypass User', 'CUSTOMER',
            0, '', v_now_ms, v_now_ms, 1
        );
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [10a]: Direct INSERT into ledger.ledger_accounts was not blocked.';
    END IF;

    v_blocked := false;
    BEGIN
        INSERT INTO ledger.ledger_transactions (
            merchant_id, id, account_id, idempotency_key, type, amount_paise,
            item_description, transaction_date_epoch_ms, created_at_epoch_ms,
            is_backdated, corrects_transaction_id, correction_reason,
            is_reversed_by_correction, sync_seq
        ) VALUES (
            v_u3, 'tx-direct', 'acc-direct', 'idem-tx-direct', 'CREDIT_GIVEN', 1000,
            'Bypass', v_now_ms, v_now_ms, false, NULL, NULL, false, 1
        );
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [10a]: Direct INSERT into ledger.ledger_transactions was not blocked.';
    END IF;

    v_blocked := false;
    BEGIN
        INSERT INTO ledger.audit_logs (
            merchant_id, id, account_id, transaction_id, action_type, summary,
            previous_amount_paise, new_amount_paise, timestamp_epoch_ms, sync_seq
        ) VALUES (
            v_u3, 'audit-direct', 'acc-direct', 'tx-direct', 'CREATED', 'Bypass',
            NULL, 1000, v_now_ms, 1
        );
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [10a]: Direct INSERT into ledger.audit_logs was not blocked.';
    END IF;

    -- 10b: Direct UPDATE on ledger.merchants attempting to backdate retention_until is overwritten
    --      to server `now() + 30 days` by trg_merchants_before_update.
    UPDATE ledger.merchants
       SET account_status = 'PENDING_DELETION',
           deletion_requested_at = '2000-01-01T00:00:00Z'::timestamptz,
           retention_until = '2000-01-02T00:00:00Z'::timestamptz
     WHERE id = v_u3
    RETURNING retention_until INTO v_retention;

    IF v_retention IS NULL OR v_retention < pg_catalog.now() + INTERVAL '29 days' THEN
        RAISE EXCEPTION 'FAIL [10b]: Retention timestamp was not server-enforced (got %).', v_retention;
    END IF;

    -- Restore U3 back to ACTIVE via RPC.
    PERFORM * FROM public.rpc_cancel_account_deletion();

    -- 10c: Direct UPDATE on ledger.merchants trying to clear auth_user_id (42501),
    --      self-archive (42501), or jump last_sync_seq (22023) fails.
    v_blocked := false;
    BEGIN
        UPDATE ledger.merchants SET auth_user_id = NULL WHERE id = v_u3;
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [10c]: Authenticated client was able to clear auth_user_id.';
    END IF;

    v_blocked := false;
    BEGIN
        UPDATE ledger.merchants
           SET account_status = 'ARCHIVED', retention_until = pg_catalog.now() + INTERVAL '1 day'
         WHERE id = v_u3;
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [10c]: Authenticated client was able to self-archive merchant.';
    END IF;

    v_blocked := false;
    BEGIN
        UPDATE ledger.merchants SET last_sync_seq = 50 WHERE id = v_u3;
    EXCEPTION WHEN SQLSTATE '22023' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [10c]: Authenticated client was able to jump last_sync_seq.';
    END IF;

    -- ------------------------------------------------------------------------
    -- Check 11: U1 Account creation, idempotency, page collision auto-reallocation, overflow guard.
    -- ------------------------------------------------------------------------
    PERFORM pg_catalog.set_config('request.jwt.claim.sub', v_u1::text, true);
    PERFORM pg_catalog.set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM pg_catalog.set_config(
        'request.jwt.claims',
        pg_catalog.json_build_object('sub', v_u1::text, 'role', 'authenticated')::text,
        true
    );

    SELECT * INTO v_acc1
      FROM public.rpc_sync_create_account(
          'acc-u1-1', 'idem-acc-u1-1', 1, 'Ramesh Kumar', 'CUSTOMER',
          50000, 'Main Market', v_now_ms, v_now_ms
      );
    IF v_acc1.was_duplicate OR v_acc1.resolved_page_number <> 1 OR v_acc1.sync_seq <> 1 THEN
        RAISE EXCEPTION 'FAIL [11]: Unexpected account create result: %', v_acc1;
    END IF;

    -- Exact retry (including trimmed whitespace normalization) returns was_duplicate = true & same receipt.
    SELECT * INTO v_acc1_dup
      FROM public.rpc_sync_create_account(
          'acc-u1-1', 'idem-acc-u1-1', 1, '  Ramesh Kumar  ', 'CUSTOMER',
          50000, '  Main Market  ', v_now_ms, v_now_ms
      );
    IF NOT v_acc1_dup.was_duplicate
        OR v_acc1_dup.server_receipt_id <> v_acc1.server_receipt_id
        OR v_acc1_dup.sync_seq <> 1 THEN
        RAISE EXCEPTION 'FAIL [11]: Idempotent account retry failed: %', v_acc1_dup;
    END IF;

    -- Idempotency key reuse with ANY mutated immutable field must fail with 40903 (IDEMPOTENCY_KEY_REUSE_MISMATCH).
    -- 11a: Changed account id
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_create_account(
            'acc-u1-other', 'idem-acc-u1-1', 1, 'Ramesh Kumar', 'CUSTOMER',
            50000, 'Main Market', v_now_ms, v_now_ms
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [11a]: Account idempotency mismatch (id) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 11b: Changed name
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_create_account(
            'acc-u1-1', 'idem-acc-u1-1', 1, 'Ramesh Altered', 'CUSTOMER',
            50000, 'Main Market', v_now_ms, v_now_ms
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [11b]: Account idempotency mismatch (name) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 11c: Changed account_type
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_create_account(
            'acc-u1-1', 'idem-acc-u1-1', 1, 'Ramesh Kumar', 'SUPPLIER',
            50000, 'Main Market', v_now_ms, v_now_ms
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [11c]: Account idempotency mismatch (account_type) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 11d: Changed opening_balance_paise
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_create_account(
            'acc-u1-1', 'idem-acc-u1-1', 1, 'Ramesh Kumar', 'CUSTOMER',
            50001, 'Main Market', v_now_ms, v_now_ms
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [11d]: Account idempotency mismatch (opening_balance_paise) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 11e: Changed village_or_notes
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_create_account(
            'acc-u1-1', 'idem-acc-u1-1', 1, 'Ramesh Kumar', 'CUSTOMER',
            50000, 'Other Market', v_now_ms, v_now_ms
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [11e]: Account idempotency mismatch (village_or_notes) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 11f: Changed created_at_epoch_ms
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_create_account(
            'acc-u1-1', 'idem-acc-u1-1', 1, 'Ramesh Kumar', 'CUSTOMER',
            50000, 'Main Market', v_now_ms - 1000, v_now_ms
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [11f]: Account idempotency mismatch (created_at_epoch_ms) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 11g: Changed updated_at_epoch_ms
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_create_account(
            'acc-u1-1', 'idem-acc-u1-1', 1, 'Ramesh Kumar', 'CUSTOMER',
            50000, 'Main Market', v_now_ms, v_now_ms + 1000
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [11g]: Account idempotency mismatch (updated_at_epoch_ms) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- Page collision (requesting page 1 again for new account) auto-reallocates to page 2.
    SELECT * INTO v_acc2
      FROM public.rpc_sync_create_account(
          'acc-u1-2', 'idem-acc-u1-2', 1, 'Gupta Wholesalers', 'SUPPLIER',
          0, 'Mandi Road', v_now_ms, v_now_ms
      );
    IF v_acc2.was_duplicate OR v_acc2.resolved_page_number <> 2 OR v_acc2.sync_seq <> 2 THEN
        RAISE EXCEPTION 'FAIL [11]: Page collision auto-reallocation failed: %', v_acc2;
    END IF;

    -- Exact retry of page-reallocated account with original requested page 1 still succeeds as duplicate.
    SELECT * INTO v_acc1_dup
      FROM public.rpc_sync_create_account(
          'acc-u1-2', 'idem-acc-u1-2', 1, 'Gupta Wholesalers', 'SUPPLIER',
          0, 'Mandi Road', v_now_ms, v_now_ms
      );
    IF NOT v_acc1_dup.was_duplicate
        OR v_acc1_dup.server_receipt_id <> v_acc2.server_receipt_id
        OR v_acc1_dup.resolved_page_number <> 2
        OR v_acc1_dup.sync_seq <> 2 THEN
        RAISE EXCEPTION 'FAIL [11]: Retry of page-reallocated account failed: %', v_acc1_dup;
    END IF;

    -- Overflow opening_balance_paise (> 100000000000) rejected with 22023.
    v_blocked := false;
    BEGIN
        PERFORM * FROM public.rpc_sync_create_account(
            'acc-u1-overflow', 'idem-acc-overflow', 3, 'Overflow Test', 'CUSTOMER',
            100000000001, '', v_now_ms, v_now_ms
        );
    EXCEPTION WHEN SQLSTATE '22023' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [11]: Opening balance overflow was not rejected with 22023.';
    END IF;

    -- ------------------------------------------------------------------------
    -- Check 12: U1 Transaction recording, idempotency, bounds, and type compatibility.
    -- ------------------------------------------------------------------------
    SELECT * INTO v_tx1
      FROM public.rpc_sync_record_transaction(
          'tx-u1-1', 'acc-u1-1', 'idem-tx-u1-1', 'CREDIT_GIVEN',
          25000, 'Atta 5kg, Oil 1L', v_now_ms, v_now_ms, false,
          'audit-u1-1', 'Added credit ₹250.00 for Ramesh Kumar'
      );
    IF v_tx1.was_duplicate OR v_tx1.sync_seq <> 3 THEN
        RAISE EXCEPTION 'FAIL [12]: Unexpected transaction insert result: %', v_tx1;
    END IF;

    -- Exact retry (including trimmed description, trimmed audit ID/summary, and NULL -> false backdated normalization) succeeds.
    SELECT * INTO v_tx1_dup
      FROM public.rpc_sync_record_transaction(
          'tx-u1-1', 'acc-u1-1', 'idem-tx-u1-1', 'CREDIT_GIVEN',
          25000, '  Atta 5kg, Oil 1L  ', v_now_ms, v_now_ms, NULL,
          '  audit-u1-1  ', '  Added credit ₹250.00 for Ramesh Kumar  '
      );
    IF NOT v_tx1_dup.was_duplicate
        OR v_tx1_dup.server_receipt_id <> v_tx1.server_receipt_id
        OR v_tx1_dup.sync_seq <> 3 THEN
        RAISE EXCEPTION 'FAIL [12]: Idempotent transaction retry failed.';
    END IF;

    -- Idempotency key reuse with ANY mutated immutable field must fail with 40903 (IDEMPOTENCY_KEY_REUSE_MISMATCH).
    -- 12a: Changed amount_paise
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_transaction(
            'tx-u1-1', 'acc-u1-1', 'idem-tx-u1-1', 'CREDIT_GIVEN',
            25001, 'Atta 5kg, Oil 1L', v_now_ms, v_now_ms, false,
            'audit-u1-1', 'Added credit ₹250.01 for Ramesh Kumar'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [12a]: Tx idempotency mismatch (amount_paise) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 12b: Changed type
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_transaction(
            'tx-u1-1', 'acc-u1-1', 'idem-tx-u1-1', 'PAYMENT_RECEIVED',
            25000, 'Atta 5kg, Oil 1L', v_now_ms, v_now_ms, false,
            'audit-u1-1', 'Payment received'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [12b]: Tx idempotency mismatch (type) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 12c: Changed account_id
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_transaction(
            'tx-u1-1', 'acc-u1-2', 'idem-tx-u1-1', 'CREDIT_GIVEN',
            25000, 'Atta 5kg, Oil 1L', v_now_ms, v_now_ms, false,
            'audit-u1-1', 'Wrong account'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [12c]: Tx idempotency mismatch (account_id) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 12d: Changed item_description
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_transaction(
            'tx-u1-1', 'acc-u1-1', 'idem-tx-u1-1', 'CREDIT_GIVEN',
            25000, 'Atta 10kg altered', v_now_ms, v_now_ms, false,
            'audit-u1-1', 'Altered description'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [12d]: Tx idempotency mismatch (item_description) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 12e: Changed transaction_date_epoch_ms
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_transaction(
            'tx-u1-1', 'acc-u1-1', 'idem-tx-u1-1', 'CREDIT_GIVEN',
            25000, 'Atta 5kg, Oil 1L', v_now_ms - 1000, v_now_ms, false,
            'audit-u1-1', 'Altered tx date'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [12e]: Tx idempotency mismatch (transaction_date_epoch_ms) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 12f: Changed created_at_epoch_ms
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_transaction(
            'tx-u1-1', 'acc-u1-1', 'idem-tx-u1-1', 'CREDIT_GIVEN',
            25000, 'Atta 5kg, Oil 1L', v_now_ms, v_now_ms + 1, false,
            'audit-u1-1', 'Altered created_at'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [12f]: Tx idempotency mismatch (created_at_epoch_ms) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 12g: Changed is_backdated
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_transaction(
            'tx-u1-1', 'acc-u1-1', 'idem-tx-u1-1', 'CREDIT_GIVEN',
            25000, 'Atta 5kg, Oil 1L', v_now_ms, v_now_ms, true,
            'audit-u1-1', 'Altered backdated'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [12g]: Tx idempotency mismatch (is_backdated) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 12h: Changed transaction id
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_transaction(
            'tx-u1-other', 'acc-u1-1', 'idem-tx-u1-1', 'CREDIT_GIVEN',
            25000, 'Atta 5kg, Oil 1L', v_now_ms, v_now_ms, false,
            'audit-u1-1', 'Altered tx id'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [12h]: Tx idempotency mismatch (id) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 12i: Isolated audit mismatch — changed audit_log_id ONLY (all tx fields & summary identical) fails with 40903.
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_transaction(
            'tx-u1-1', 'acc-u1-1', 'idem-tx-u1-1', 'CREDIT_GIVEN',
            25000, 'Atta 5kg, Oil 1L', v_now_ms, v_now_ms, false,
            'audit-u1-1-different', 'Added credit ₹250.00 for Ramesh Kumar'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [12i]: Tx idempotency mismatch (audit_log_id) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 12j: Isolated audit mismatch — changed audit_summary ONLY (all tx fields & audit_log_id identical) fails with 40903.
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_transaction(
            'tx-u1-1', 'acc-u1-1', 'idem-tx-u1-1', 'CREDIT_GIVEN',
            25000, 'Atta 5kg, Oil 1L', v_now_ms, v_now_ms, false,
            'audit-u1-1', 'Tampered audit summary for Ramesh Kumar'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [12j]: Tx idempotency mismatch (audit_summary) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- Incompatible type for CUSTOMER account rejected with 22023.
    v_blocked := false;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_transaction(
            'tx-u1-badtype', 'acc-u1-1', 'idem-tx-badtype', 'SUPPLIER_PURCHASE',
            1000, 'Invalid', v_now_ms, v_now_ms, false,
            'audit-u1-badtype', 'Invalid'
        );
    EXCEPTION WHEN SQLSTATE '22023' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [12]: Incompatible transaction type for CUSTOMER was not rejected with 22023.';
    END IF;

    -- Amount > MAX_SINGLE_TRANSACTION_PAISE (1000000000) rejected with 22023.
    v_blocked := false;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_transaction(
            'tx-u1-max', 'acc-u1-1', 'idem-tx-max', 'CREDIT_GIVEN',
            1000000001, 'Too large', v_now_ms, v_now_ms, false,
            'audit-u1-max', 'Too large'
        );
    EXCEPTION WHEN SQLSTATE '22023' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [12]: Amount above 1000000000 paise was not rejected with 22023.';
    END IF;

    -- ------------------------------------------------------------------------
    -- Check 13: U1 Audit Correction + Strict Validation + Duplicate/Chain Rejections.
    -- ------------------------------------------------------------------------
    -- 13a: Account mismatch rejected with 22023.
    v_blocked := false;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-badacc', 'tx-u1-1', 'acc-u1-2', 'idem-corr-badacc',
            'SUPPLIER_PURCHASE', 20000, 'Wrong account', 'Typo',
            v_now_ms, v_now_ms + 100, false, 'audit-corr-badacc', 'Wrong account'
        );
    EXCEPTION WHEN SQLSTATE '22023' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13a]: Correction with mismatched account_id was not rejected with 22023.';
    END IF;

    -- 13b: Date mismatch rejected with 22023.
    v_blocked := false;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-baddate', 'tx-u1-1', 'acc-u1-1', 'idem-corr-baddate',
            'CREDIT_GIVEN', 20000, 'Wrong date', 'Typo',
            v_now_ms - 86400000, v_now_ms + 100, false, 'audit-corr-baddate', 'Wrong date'
        );
    EXCEPTION WHEN SQLSTATE '22023' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13b]: Correction with altered transaction_date was not rejected with 22023.';
    END IF;

    -- 13c: Valid correction succeeds atomically (reverses original + inserts correction + audit log).
    SELECT * INTO v_corr1
      FROM public.rpc_sync_record_correction(
          'tx-u1-corr-1', 'tx-u1-1', 'acc-u1-1', 'idem-corr-u1-1',
          'CREDIT_GIVEN', 22000, 'Atta 5kg corrected', 'Price typo ₹250 -> ₹220',
          v_now_ms, v_now_ms + 500, false,
          'audit-u1-corr-1', 'Corrected ₹250.00 -> ₹220.00'
      );
    IF v_corr1.was_duplicate OR v_corr1.sync_seq <> 4 THEN
        RAISE EXCEPTION 'FAIL [13c]: Unexpected correction result: %', v_corr1;
    END IF;

    -- Verify all 3 deferred constraint triggers pass right now, then restore DEFERRED for subsequent RPCs.
    SET CONSTRAINTS ALL IMMEDIATE;
    SET CONSTRAINTS ALL DEFERRED;

    -- 13d: Exact idempotent correction retry (including trimmed description/reason/audit ID/summary & NULL -> false backdated) succeeds.
    SELECT * INTO v_corr1_dup
      FROM public.rpc_sync_record_correction(
          'tx-u1-corr-1', 'tx-u1-1', 'acc-u1-1', 'idem-corr-u1-1',
          'CREDIT_GIVEN', 22000, '  Atta 5kg corrected  ', '  Price typo ₹250 -> ₹220  ',
          v_now_ms, v_now_ms + 500, NULL,
          '  audit-u1-corr-1  ', '  Corrected ₹250.00 -> ₹220.00  '
      );
    IF NOT v_corr1_dup.was_duplicate
        OR v_corr1_dup.server_receipt_id <> v_corr1.server_receipt_id
        OR v_corr1_dup.sync_seq <> 4 THEN
        RAISE EXCEPTION 'FAIL [13d]: Idempotent correction retry failed.';
    END IF;

    -- Exact retry of original tx (`tx-u1-1`) AFTER reversal still returns was_duplicate = true (mutable reversal flag excluded).
    SELECT * INTO v_tx1_dup
      FROM public.rpc_sync_record_transaction(
          'tx-u1-1', 'acc-u1-1', 'idem-tx-u1-1', 'CREDIT_GIVEN',
          25000, 'Atta 5kg, Oil 1L', v_now_ms, v_now_ms, false,
          'audit-u1-1', 'Added credit ₹250.00 for Ramesh Kumar'
      );
    IF NOT v_tx1_dup.was_duplicate OR v_tx1_dup.server_receipt_id <> v_tx1.server_receipt_id THEN
        RAISE EXCEPTION 'FAIL [13d]: Retry of reversed original tx failed.';
    END IF;

    -- Correction idempotency key reuse with ANY mutated immutable field must fail with 40903 (IDEMPOTENCY_KEY_REUSE_MISMATCH).
    -- 13d-1: Changed new_amount_paise
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-1', 'tx-u1-1', 'acc-u1-1', 'idem-corr-u1-1',
            'CREDIT_GIVEN', 22001, 'Atta 5kg corrected', 'Price typo ₹250 -> ₹220',
            v_now_ms, v_now_ms + 500, false,
            'audit-u1-corr-1', 'Corrected ₹250.00 -> ₹220.01'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13d-1]: Correction idempotency mismatch (amount) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 13d-2: Changed new_type
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-1', 'tx-u1-1', 'acc-u1-1', 'idem-corr-u1-1',
            'PAYMENT_RECEIVED', 22000, 'Atta 5kg corrected', 'Price typo ₹250 -> ₹220',
            v_now_ms, v_now_ms + 500, false,
            'audit-u1-corr-1', 'Changed type'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13d-2]: Correction idempotency mismatch (type) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 13d-3: Changed original_transaction_id
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-1', 'tx-u1-other', 'acc-u1-1', 'idem-corr-u1-1',
            'CREDIT_GIVEN', 22000, 'Atta 5kg corrected', 'Price typo ₹250 -> ₹220',
            v_now_ms, v_now_ms + 500, false,
            'audit-u1-corr-1', 'Changed original tx'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13d-3]: Correction idempotency mismatch (original_transaction_id) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 13d-4: Changed new_item_description
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-1', 'tx-u1-1', 'acc-u1-1', 'idem-corr-u1-1',
            'CREDIT_GIVEN', 22000, 'Atta 5kg tampered', 'Price typo ₹250 -> ₹220',
            v_now_ms, v_now_ms + 500, false,
            'audit-u1-corr-1', 'Changed description'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13d-4]: Correction idempotency mismatch (description) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 13d-5: Changed correction_reason
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-1', 'tx-u1-1', 'acc-u1-1', 'idem-corr-u1-1',
            'CREDIT_GIVEN', 22000, 'Atta 5kg corrected', 'Different reason',
            v_now_ms, v_now_ms + 500, false,
            'audit-u1-corr-1', 'Changed reason'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13d-5]: Correction idempotency mismatch (correction_reason) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 13d-6: Changed transaction_date_epoch_ms
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-1', 'tx-u1-1', 'acc-u1-1', 'idem-corr-u1-1',
            'CREDIT_GIVEN', 22000, 'Atta 5kg corrected', 'Price typo ₹250 -> ₹220',
            v_now_ms - 1000, v_now_ms + 500, false,
            'audit-u1-corr-1', 'Changed tx date'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13d-6]: Correction idempotency mismatch (transaction_date) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 13d-7: Changed created_at_epoch_ms
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-1', 'tx-u1-1', 'acc-u1-1', 'idem-corr-u1-1',
            'CREDIT_GIVEN', 22000, 'Atta 5kg corrected', 'Price typo ₹250 -> ₹220',
            v_now_ms, v_now_ms + 501, false,
            'audit-u1-corr-1', 'Changed created_at'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13d-7]: Correction idempotency mismatch (created_at) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 13d-8: Changed is_backdated
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-1', 'tx-u1-1', 'acc-u1-1', 'idem-corr-u1-1',
            'CREDIT_GIVEN', 22000, 'Atta 5kg corrected', 'Price typo ₹250 -> ₹220',
            v_now_ms, v_now_ms + 500, true,
            'audit-u1-corr-1', 'Changed backdated'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13d-8]: Correction idempotency mismatch (is_backdated) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 13d-9: Cross-RPC idempotency key reuse (correction key replayed on rpc_sync_record_transaction) fails with 40903.
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_transaction(
            'tx-u1-corr-1', 'acc-u1-1', 'idem-corr-u1-1', 'CREDIT_GIVEN',
            22000, 'Atta 5kg corrected', v_now_ms, v_now_ms + 500, false,
            'audit-u1-corr-1', 'Cross-RPC replay'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13d-9]: Cross-RPC key reuse (correction -> transaction) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 13d-10: Changed correction_id
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-other', 'tx-u1-1', 'acc-u1-1', 'idem-corr-u1-1',
            'CREDIT_GIVEN', 22000, 'Atta 5kg corrected', 'Price typo ₹250 -> ₹220',
            v_now_ms, v_now_ms + 500, false,
            'audit-u1-corr-1', 'Changed corr id'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13d-10]: Correction idempotency mismatch (correction_id) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 13d-11: Changed account_id
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-1', 'tx-u1-1', 'acc-u1-2', 'idem-corr-u1-1',
            'CREDIT_GIVEN', 22000, 'Atta 5kg corrected', 'Price typo ₹250 -> ₹220',
            v_now_ms, v_now_ms + 500, false,
            'audit-u1-corr-1', 'Changed account id'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13d-11]: Correction idempotency mismatch (account_id) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 13d-12: Cross-RPC idempotency key reuse (regular tx key replayed on rpc_sync_record_correction) fails with 40903.
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-1', 'tx-u1-other', 'acc-u1-1', 'idem-tx-u1-1',
            'CREDIT_GIVEN', 25000, 'Atta 5kg, Oil 1L', 'Cross-RPC replay',
            v_now_ms, v_now_ms, false,
            'audit-u1-1', 'Cross-RPC replay'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13d-12]: Cross-RPC key reuse (transaction -> correction) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 13d-13: Isolated audit mismatch — changed audit_log_id ONLY (all correction fields & summary identical) fails with 40903.
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-1', 'tx-u1-1', 'acc-u1-1', 'idem-corr-u1-1',
            'CREDIT_GIVEN', 22000, 'Atta 5kg corrected', 'Price typo ₹250 -> ₹220',
            v_now_ms, v_now_ms + 500, false,
            'audit-u1-corr-1-different', 'Corrected ₹250.00 -> ₹220.00'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13d-13]: Correction idempotency mismatch (audit_log_id) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 13d-14: Isolated audit mismatch — changed audit_summary ONLY (all correction fields & audit_log_id identical) fails with 40903.
    v_blocked := false; v_errcode := NULL; v_msg := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-1', 'tx-u1-1', 'acc-u1-1', 'idem-corr-u1-1',
            'CREDIT_GIVEN', 22000, 'Atta 5kg corrected', 'Price typo ₹250 -> ₹220',
            v_now_ms, v_now_ms + 500, false,
            'audit-u1-corr-1', 'Tampered correction audit summary'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_msg = MESSAGE_TEXT;
        IF v_errcode = '40903' AND v_msg = 'IDEMPOTENCY_KEY_REUSE_MISMATCH' THEN v_blocked := true; END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13d-14]: Correction idempotency mismatch (audit_summary) did not raise 40903 (got %, %).', v_errcode, v_msg;
    END IF;

    -- 13e: Second correction targeting already-reversed original fails with 40901 + existing corr ID detail.
    v_blocked := false;
    v_errcode := NULL;
    v_detail := NULL;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-2', 'tx-u1-1', 'acc-u1-1', 'idem-corr-u1-2',
            'CREDIT_GIVEN', 21000, 'Second attempt', 'Duplicate correction',
            v_now_ms, v_now_ms + 1000, false,
            'audit-u1-corr-2', 'Duplicate correction'
        );
    EXCEPTION WHEN OTHERS THEN
        GET STACKED DIAGNOSTICS v_errcode = RETURNED_SQLSTATE, v_detail = PG_EXCEPTION_DETAIL;
        IF v_errcode = '40901' AND v_detail = 'tx-u1-corr-1' THEN
            v_blocked := true;
        END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13e]: Duplicate correction on reversed tx did not raise 40901 with detail tx-u1-corr-1 (got %, %).',
            v_errcode, v_detail;
    END IF;

    -- 13f: Attempting to correct an existing correction fails with 40902.
    v_blocked := false;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u1-corr-chain', 'tx-u1-corr-1', 'acc-u1-1', 'idem-corr-chain',
            'CREDIT_GIVEN', 21000, 'Chain attempt', 'Chained correction',
            v_now_ms, v_now_ms + 1000, false,
            'audit-u1-corr-chain', 'Chained correction'
        );
    EXCEPTION WHEN SQLSTATE '40902' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [13f]: Correcting an existing correction was not rejected with 40902.';
    END IF;

    -- Record a second unreversed transaction (`tx-u1-2`, sync_seq = 5) for immutability & deferred trigger checks.
    SELECT * INTO v_tx2
      FROM public.rpc_sync_record_transaction(
          'tx-u1-2', 'acc-u1-2', 'idem-tx-u1-2', 'SUPPLIER_PURCHASE',
          100000, 'Sugar 20kg wholesale', v_now_ms, v_now_ms + 1500, false,
          'audit-u1-2', 'Supplier purchase ₹1000.00'
      );
    IF v_tx2.was_duplicate OR v_tx2.sync_seq <> 5 THEN
        RAISE EXCEPTION 'FAIL [13g]: Unexpected second transaction result: %', v_tx2;
    END IF;

    -- ------------------------------------------------------------------------
    -- Check 14: Direct Immutability, Delete-Block, and All 3 Deferred Constraint Triggers.
    -- ------------------------------------------------------------------------
    -- 14a: Direct DELETE on all 4 base tables fails with 42501 (DELETE privilege revoked).
    v_blocked := false;
    BEGIN
        DELETE FROM ledger.merchants WHERE id = v_u1;
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [14a]: DELETE on ledger.merchants was not blocked with 42501.';
    END IF;

    v_blocked := false;
    BEGIN
        DELETE FROM ledger.ledger_accounts WHERE id = 'acc-u1-1';
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [14a]: DELETE on ledger.ledger_accounts was not blocked with 42501.';
    END IF;

    v_blocked := false;
    BEGIN
        DELETE FROM ledger.ledger_transactions WHERE id = 'tx-u1-1';
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [14a]: DELETE on ledger.ledger_transactions was not blocked with 42501.';
    END IF;

    v_blocked := false;
    BEGIN
        DELETE FROM ledger.audit_logs WHERE id = 'audit-u1-1';
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [14a]: DELETE on ledger.audit_logs was not blocked with 42501.';
    END IF;

    -- 14b: Direct UPDATE on append-only tables (`ledger_accounts`, `audit_logs`) fails with 42501.
    v_blocked := false;
    BEGIN
        UPDATE ledger.ledger_accounts SET name = 'Tampered' WHERE id = 'acc-u1-1';
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [14b]: UPDATE on ledger.ledger_accounts was not blocked with 42501.';
    END IF;

    v_blocked := false;
    BEGIN
        UPDATE ledger.audit_logs SET summary = 'Tampered' WHERE id = 'audit-u1-1';
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [14b]: UPDATE on ledger.audit_logs was not blocked with 42501.';
    END IF;

    -- 14c: Direct UPDATE mutating `amount_paise` on unreversed tx (`tx-u1-2`) fails in BEFORE UPDATE trigger (42501);
    --      Direct UPDATE on correction row (`tx-u1-corr-1`) is filtered by RLS USING (0 rows affected).
    v_blocked := false;
    BEGIN
        UPDATE ledger.ledger_transactions
           SET amount_paise = 1, is_reversed_by_correction = true
         WHERE id = 'tx-u1-2';
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [14c]: Direct UPDATE mutating amount_paise on tx-u1-2 was not blocked with 42501.';
    END IF;

    UPDATE ledger.ledger_transactions
       SET amount_paise = 1
     WHERE id = 'tx-u1-corr-1';
    GET DIAGNOSTICS v_row_cnt = ROW_COUNT;
    IF v_row_cnt <> 0 THEN
        RAISE EXCEPTION 'FAIL [14c]: Direct UPDATE on correction row modified % rows (expected 0 under RLS).',
            v_row_cnt;
    END IF;

    -- 14d: Deferred trigger #1 (`trg_ledger_tx_verify_audit_log`): orphan tx without audit log fails (23514).
    v_blocked := false;
    v_msg := NULL;
    BEGIN
        INSERT INTO ledger.ledger_transactions (
            merchant_id, id, account_id, idempotency_key, type, amount_paise,
            item_description, transaction_date_epoch_ms, created_at_epoch_ms,
            is_backdated, corrects_transaction_id, correction_reason,
            is_reversed_by_correction, sync_seq
        ) VALUES (
            v_u1, 'tx-orphan-no-audit', 'acc-u1-1', 'idem-orphan-no-audit', 'CREDIT_GIVEN', 1000,
            'Orphan', v_now_ms, v_now_ms, false, NULL, NULL, false, 5
        );
        SET CONSTRAINTS ALL IMMEDIATE;
    EXCEPTION WHEN SQLSTATE '23514' THEN
        GET STACKED DIAGNOSTICS v_msg = MESSAGE_TEXT;
        IF v_msg LIKE '%audit log%' THEN
            v_blocked := true;
        END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [14d]: Orphan tx without audit log was not caught by verify_audit_log (msg=%).', v_msg;
    END IF;

    -- 14e: Direct INSERT of pre-reversed transaction (`is_reversed_by_correction = true`) fails immediately (22023).
    v_blocked := false;
    BEGIN
        INSERT INTO ledger.ledger_transactions (
            merchant_id, id, account_id, idempotency_key, type, amount_paise,
            item_description, transaction_date_epoch_ms, created_at_epoch_ms,
            is_backdated, corrects_transaction_id, correction_reason,
            is_reversed_by_correction, sync_seq
        ) VALUES (
            v_u1, 'tx-prereversed', 'acc-u1-1', 'idem-prereversed', 'CREDIT_GIVEN', 1000,
            'Pre-reversed', v_now_ms, v_now_ms, false, NULL, NULL, true, 5
        );
    EXCEPTION WHEN SQLSTATE '22023' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [14e]: Pre-reversed transaction INSERT was not blocked with 22023.';
    END IF;

    -- 14f: Deferred trigger #2 (`trg_ledger_tx_verify_reversal_pair`): reversal without correction row fails (23514).
    v_blocked := false;
    v_msg := NULL;
    BEGIN
        UPDATE ledger.ledger_transactions
           SET is_reversed_by_correction = true
         WHERE id = 'tx-u1-2';
        SET CONSTRAINTS ALL IMMEDIATE;
    EXCEPTION WHEN SQLSTATE '23514' THEN
        GET STACKED DIAGNOSTICS v_msg = MESSAGE_TEXT;
        IF v_msg LIKE '%matching correction%' THEN
            v_blocked := true;
        END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [14f]: Reversal without correction row was not caught by verify_reversal_pair (msg=%).',
            v_msg;
    END IF;

    -- 14g: Deferred trigger #3 (`trg_ledger_tx_verify_correction_reverses_orig`): correction inserted
    --      with audit log but WITHOUT reversing original fails (23514).
    v_blocked := false;
    v_msg := NULL;
    BEGIN
        INSERT INTO ledger.ledger_transactions (
            merchant_id, id, account_id, idempotency_key, type, amount_paise,
            item_description, transaction_date_epoch_ms, created_at_epoch_ms,
            is_backdated, corrects_transaction_id, correction_reason,
            is_reversed_by_correction, sync_seq
        ) VALUES (
            v_u1, 'tx-u1-corr-orphan', 'acc-u1-2', 'idem-corr-orphan', 'SUPPLIER_PURCHASE', 90000,
            'Bypass correction', v_now_ms, v_now_ms + 2000,
            false, 'tx-u1-2', 'Bypass test', false, 5
        );
        INSERT INTO ledger.audit_logs (
            merchant_id, id, account_id, transaction_id, action_type, summary,
            previous_amount_paise, new_amount_paise, timestamp_epoch_ms, sync_seq
        ) VALUES (
            v_u1, 'audit-u1-corr-orphan', 'acc-u1-2', 'tx-u1-corr-orphan', 'CORRECTED',
            'Bypass test', 100000, 90000, v_now_ms + 2000, 5
        );
        SET CONSTRAINTS ALL IMMEDIATE;
    EXCEPTION WHEN SQLSTATE '23514' THEN
        GET STACKED DIAGNOSTICS v_msg = MESSAGE_TEXT;
        IF v_msg LIKE '%without reversing original%' THEN
            v_blocked := true;
        END IF;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [14g]: Correction without reversing original was not caught by verify_correction_reverses_orig (msg=%).',
            v_msg;
    END IF;

    -- ------------------------------------------------------------------------
    -- Check 15: Lossless Keyset Pagination across Shared `sync_seq` (= 4) with page_size = 1.
    --   `tx-u1-1` (sync_seq=4), `tx-u1-corr-1` (sync_seq=4), `tx-u1-2` (sync_seq=5).
    -- ------------------------------------------------------------------------
    SELECT * INTO v_page1 FROM public.rpc_pull_transactions(0, '', NULL, 1);
    IF v_page1.id <> 'tx-u1-1' OR v_page1.sync_seq <> 4 OR NOT v_page1.is_reversed_by_correction THEN
        RAISE EXCEPTION 'FAIL [15]: Page 1 of shared-seq pull unexpected: %', v_page1;
    END IF;

    v_cursor_seq := v_page1.sync_seq;
    v_cursor_id := v_page1.id;
    v_upper := v_page1.upper_bound_seq;

    SELECT * INTO v_page2 FROM public.rpc_pull_transactions(v_cursor_seq, v_cursor_id, v_upper, 1);
    IF v_page2.id <> 'tx-u1-corr-1' OR v_page2.sync_seq <> 4 OR v_page2.corrects_transaction_id <> 'tx-u1-1' THEN
        RAISE EXCEPTION 'FAIL [15]: Page 2 of shared-seq pull unexpected: %', v_page2;
    END IF;

    SELECT * INTO v_page3 FROM public.rpc_pull_transactions(v_page2.sync_seq, v_page2.id, v_upper, 1);
    IF v_page3.id <> 'tx-u1-2' OR v_page3.sync_seq <> 5 THEN
        RAISE EXCEPTION 'FAIL [15]: Page 3 of pull unexpected: %', v_page3;
    END IF;

    SELECT pg_catalog.count(*) INTO v_pull_cnt
      FROM public.rpc_pull_transactions(v_page3.sync_seq, v_page3.id, v_upper, 1);
    IF v_pull_cnt <> 0 THEN
        RAISE EXCEPTION 'FAIL [15]: Expected 0 rows after final keyset cursor, got %.', v_pull_cnt;
    END IF;

    -- Verify p_page_size and p_upper_bound_seq clamping (e.g., 999999 and -5 do not error).
    SELECT pg_catalog.count(*) INTO v_pull_cnt FROM public.rpc_pull_transactions(0, '', 999999, 999999);
    IF v_pull_cnt <> 3 THEN
        RAISE EXCEPTION 'FAIL [15]: Clamped pull expected 3 transactions, got %.', v_pull_cnt;
    END IF;

    SELECT pg_catalog.count(*) INTO v_pull_cnt FROM public.rpc_pull_transactions(0, '', -5, -5);
    IF v_pull_cnt <> 0 THEN
        RAISE EXCEPTION 'FAIL [15]: Negative upper_bound_seq pull expected 0 transactions, got %.', v_pull_cnt;
    END IF;

    -- ------------------------------------------------------------------------
    -- Check 16: Strict Cross-Tenant Isolation (U2 cannot see, modify, write, or correct U1's data).
    -- ------------------------------------------------------------------------
    PERFORM pg_catalog.set_config('request.jwt.claim.sub', v_u2::text, true);
    PERFORM pg_catalog.set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM pg_catalog.set_config(
        'request.jwt.claims',
        pg_catalog.json_build_object('sub', v_u2::text, 'role', 'authenticated')::text,
        true
    );

    SELECT pg_catalog.count(*) INTO v_pull_cnt FROM public.rpc_pull_accounts(0, '', NULL, 200);
    IF v_pull_cnt <> 0 THEN
        RAISE EXCEPTION 'FAIL [16]: U2 saw % accounts belonging to U1!', v_pull_cnt;
    END IF;

    SELECT pg_catalog.count(*) INTO v_pull_cnt FROM public.rpc_pull_transactions(0, '', NULL, 200);
    IF v_pull_cnt <> 0 THEN
        RAISE EXCEPTION 'FAIL [16]: U2 saw % transactions belonging to U1!', v_pull_cnt;
    END IF;

    SELECT pg_catalog.count(*) INTO v_pull_cnt FROM public.rpc_pull_audit_logs(0, '', NULL, 200);
    IF v_pull_cnt <> 0 THEN
        RAISE EXCEPTION 'FAIL [16]: U2 saw % audit logs belonging to U1!', v_pull_cnt;
    END IF;

    -- U2 cannot update U1's merchant row (RLS USING filters to 0 rows).
    UPDATE ledger.merchants SET shop_name = 'Hijacked' WHERE id = v_u1;
    GET DIAGNOSTICS v_row_cnt = ROW_COUNT;
    IF v_row_cnt <> 0 THEN
        RAISE EXCEPTION 'FAIL [16]: U2 updated % rows of U1 merchant!', v_row_cnt;
    END IF;

    -- U2 cannot post a transaction into U1's account_id (P0002 ACCOUNT_NOT_FOUND).
    v_blocked := false;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_transaction(
            'tx-u2-xtenant', 'acc-u1-1', 'idem-u2-xtenant', 'CREDIT_GIVEN',
            1000, 'Cross tenant attack', v_now_ms, v_now_ms, false,
            'audit-u2-xtenant', 'Attack'
        );
    EXCEPTION WHEN SQLSTATE 'P0002' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [16]: U2 was able to post into U1 account!';
    END IF;

    -- U2 cannot correct U1's transaction (P0002 ORIGINAL_TRANSACTION_NOT_FOUND).
    v_blocked := false;
    BEGIN
        PERFORM * FROM public.rpc_sync_record_correction(
            'tx-u2-xcorr', 'tx-u1-2', 'acc-u1-2', 'idem-u2-xcorr',
            'SUPPLIER_PURCHASE', 1000, 'Cross tenant corr', 'Attack',
            v_now_ms, v_now_ms + 2000, false, 'audit-u2-xcorr', 'Attack'
        );
    EXCEPTION WHEN SQLSTATE 'P0002' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [16]: U2 was able to correct U1 transaction!';
    END IF;

    -- U2 direct INSERT targeting U1's merchant_id fails with 42501
    -- (blocked by FORCE RLS inside BEFORE INSERT merchant lookup AND WITH CHECK).
    v_blocked := false;
    BEGIN
        INSERT INTO ledger.ledger_accounts (
            merchant_id, id, idempotency_key, page_number, name, account_type,
            opening_balance_paise, village_or_notes, created_at_epoch_ms, updated_at_epoch_ms, sync_seq
        ) VALUES (
            v_u1, 'acc-u2-forge', 'idem-u2-forge', 99, 'Forged', 'CUSTOMER',
            0, '', v_now_ms, v_now_ms, 1
        );
    EXCEPTION WHEN SQLSTATE '42501' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [16]: U2 forged direct INSERT with U1 merchant_id!';
    END IF;

    -- ------------------------------------------------------------------------
    -- Check 17: Deletion Request Grace Window Blocks Writes, Cancellation Restores Access.
    -- ------------------------------------------------------------------------
    PERFORM pg_catalog.set_config('request.jwt.claim.sub', v_u1::text, true);
    PERFORM pg_catalog.set_config('request.jwt.claim.role', 'authenticated', true);
    PERFORM pg_catalog.set_config(
        'request.jwt.claims',
        pg_catalog.json_build_object('sub', v_u1::text, 'role', 'authenticated')::text,
        true
    );

    SELECT * INTO v_del FROM public.rpc_request_account_deletion();
    IF v_del.account_status <> 'PENDING_DELETION'
        OR v_del.deletion_requested_at IS NULL
        OR v_del.retention_until < pg_catalog.now() + INTERVAL '29 days' THEN
        RAISE EXCEPTION 'FAIL [17]: Unexpected deletion request response: %', v_del;
    END IF;

    -- Writes while PENDING_DELETION must be blocked (28000 ACTIVE_MERCHANT_NOT_FOUND).
    v_blocked := false;
    BEGIN
        PERFORM * FROM public.rpc_sync_create_account(
            'acc-u1-blocked', 'idem-u1-blocked', 10, 'Blocked', 'CUSTOMER',
            0, '', v_now_ms, v_now_ms
        );
    EXCEPTION WHEN SQLSTATE '28000' THEN
        v_blocked := true;
    END;
    IF NOT v_blocked THEN
        RAISE EXCEPTION 'FAIL [17]: Account creation succeeded while PENDING_DELETION.';
    END IF;

    SELECT * INTO v_cancel FROM public.rpc_cancel_account_deletion();
    IF v_cancel.account_status <> 'ACTIVE' THEN
        RAISE EXCEPTION 'FAIL [17]: Deletion cancellation did not restore ACTIVE status.';
    END IF;

    RAISE NOTICE 'PASS [8-17]: JWT auth, bootstrap, direct-bypass defenses, idempotency, page collision, corrections, immutability, all 3 deferred triggers, keyset pagination, cross-tenant isolation, and deletion grace window verified.';
END $$;

RESET ROLE;

-- ============================================================================
-- PART 4: Financial Retention Safety as `postgres`
--   Deleting `auth.users` NEVER Cascade-Deletes Ledger Data
-- ============================================================================
DO $$
DECLARE
    v_u1 uuid := '11111111-1111-4111-8111-111111111111';
    v_merchant ledger.merchants%ROWTYPE;
    v_acc_cnt integer;
    v_tx_cnt integer;
    v_audit_cnt integer;
BEGIN
    -- Check 18: Delete U1 from auth.users -> merchant becomes ARCHIVED with auth_user_id = NULL
    --           and >= 5-year retention_until; ALL accounts, transactions, and audit logs survive.
    DELETE FROM auth.users WHERE id = v_u1;

    SELECT * INTO v_merchant FROM ledger.merchants WHERE id = v_u1;
    IF NOT FOUND THEN
        RAISE EXCEPTION 'FAIL [18]: ledger.merchants row was cascade-deleted when auth.users row was deleted!';
    END IF;

    IF v_merchant.auth_user_id IS NOT NULL
        OR v_merchant.account_status <> 'ARCHIVED'
        OR v_merchant.retention_until IS NULL
        OR v_merchant.retention_until < pg_catalog.now() + INTERVAL '4 years 360 days' THEN
        RAISE EXCEPTION 'FAIL [18]: Archived merchant state invalid after auth.users delete: %', v_merchant;
    END IF;

    SELECT pg_catalog.count(*) INTO v_acc_cnt FROM ledger.ledger_accounts WHERE merchant_id = v_u1;
    SELECT pg_catalog.count(*) INTO v_tx_cnt FROM ledger.ledger_transactions WHERE merchant_id = v_u1;
    SELECT pg_catalog.count(*) INTO v_audit_cnt FROM ledger.audit_logs WHERE merchant_id = v_u1;

    IF v_acc_cnt <> 2 OR v_tx_cnt <> 3 OR v_audit_cnt <> 3 THEN
        RAISE EXCEPTION 'FAIL [18]: Financial records lost on auth.users delete (acc=%, tx=%, audit=%).',
            v_acc_cnt, v_tx_cnt, v_audit_cnt;
    END IF;

    RAISE NOTICE 'PASS [18]: auth.users deletion archived merchant with 5-year retention and preserved 100%% of financial records.';
    RAISE NOTICE 'ALL SIMPBOOK PHASE 3A SECURITY & RLS CHECKS PASSED (18/18 groups)';
END $$;

-- Roll back all synthetic test users and rows cleanly.
ROLLBACK;
