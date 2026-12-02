-- Unified view for active (non-deleted) transactions with a single source of
-- truth for `effective_type` ('transfer' | 'income' | 'investment' | 'expense').
CREATE OR REPLACE VIEW classified_transactions
WITH (security_invoker = true) AS
SELECT
    t.id,
    t.user_id,
    t.statement_id,
    t.bank,
    t.account_label,
    t.txn_date,
    t.value_date,
    t.description,
    t.raw_description,
    t.amount,
    t.direction,
    t.balance,
    t.bank_ref,
    t.category,
    t.is_transfer,
    t.notes,
    t.version,
    t.rev,
    t.base_rev,
    t.deleted,
    t.updated_at,
    t.client_id,
    t.sms_source,
    CASE
        WHEN t.is_transfer THEN 'transfer'
        WHEN t.direction = 'credit' THEN 'income'
        WHEN EXISTS (
            SELECT 1
            FROM categories c
            WHERE c.user_id = t.user_id
              AND c.name = t.category
              AND c.txn_type = 'investment'
        ) THEN 'investment'
        ELSE 'expense'
    END AS effective_type
FROM transactions t
WHERE NOT t.deleted;

DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'khata_ro') THEN
        GRANT SELECT ON classified_transactions TO khata_ro;
    END IF;
END $$;

-- Statement-only CC bill settlement matcher (CRED/AutoPay/BillDesk) so bank
-- statement uploads don't require a matching CC statement, while SMS sync
-- continues to pair CRED funding via `reconcile_card_repayments`.
CREATE OR REPLACE FUNCTION is_statement_cc_settlement(description text, direction text, bank text)
RETURNS boolean LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
    WITH normalized AS (
        SELECT trim(regexp_replace(upper(coalesce(description, '')), '[^A-Z0-9]+', ' ', 'g')) AS d
    )
    SELECT d !~ '\m(REFUND|REVERSAL|REVERSED|CASHBACK|REWARD|WAIVER|CREDIT ADJUSTMENT|PAYMENT AT)\M'
      AND (
        (direction = 'debit' AND (
            d ~ '\m(CRED CLUB|CREDCLUB|CRED PAYMENT|CRED BILL|UPI CRED|ACH D CRED)\M'
            OR (d ~ '\m(CREDIT CARD|CREDITCARD|CC|CCPMT|HDFCCC|SBICARD|ICICICC|BILLDESK CC|BBPS CC)\M'
                AND d ~ '\m(PAYMENT|REPAYMENT|PMT|BILL|TOWARDS|PAID|AUTODEBIT|AUTOPAY)\M')
        ))
        OR (direction = 'credit' AND upper(coalesce(bank, '')) = 'GENERIC_CC'
            AND d ~ '\m(PAYMENT RECEIVED|PAYMENT THANK YOU|BBPS|BILLDESK|CRED|NEFT|IMPS|RTGS|UPI|AUTO DEBIT|NACH|ECS|CHEQUE|INTERNET BANKING|MOBILE BANKING|PAYMENT CREDITED|PAYMENT SETTLEMENT)\M')
      )
    FROM normalized;
$$;

-- Unified insert-time transfer classifier: CC repayments, statement CC
-- settlements, category='Transfer' / SELF TRANSFER, and own `user_accounts`.
CREATE OR REPLACE FUNCTION classify_new_card_repayment() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    full_text text := coalesce(NEW.description, '') || ' ' || coalesce(NEW.raw_description, '');
BEGIN
    NEW.is_transfer := NEW.is_transfer
        OR is_card_repayment(full_text, NEW.direction, NEW.bank = 'GENERIC_CC')
        OR (NEW.statement_id IS NOT NULL AND is_statement_cc_settlement(full_text, NEW.direction, NEW.bank))
        OR NEW.category = 'Transfer'
        OR upper(full_text) ~ '\mSELF TRANSFER\M'
        OR EXISTS (
            SELECT 1 FROM user_accounts ua
            WHERE ua.user_id = NEW.user_id
              AND length(btrim(ua.identifier)) >= 3
              AND position(upper(btrim(ua.identifier)) IN upper(full_text)) > 0
        );
    RETURN NEW;
END;
$$;
