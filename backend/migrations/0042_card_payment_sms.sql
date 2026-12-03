-- Card-bill SMS handling:
--  * "including convenience fee (if any)" no longer hides a bill payment.
--  * "Sent Rs.X ... To <issuer> Credit Card" bank debits are card repayments.
--  * SMS rows keep the exact message in `notes`, so the insert classifier reads it.
--  * A card-app "bill payment ... successful" alert is merged into the bank debit.
CREATE OR REPLACE FUNCTION is_card_repayment(description text, direction text, card_account boolean DEFAULT false)
RETURNS boolean LANGUAGE sql IMMUTABLE PARALLEL SAFE AS $$
    WITH normalized AS (
        SELECT regexp_replace(
            trim(regexp_replace(upper(coalesce(description, '')), '[^A-Z0-9]+', ' ', 'g')),
            '\m(INCLUDING|EXCLUDING|INCL|WITH|NO)( (A|THE|ANY))? ((CONVENIENCE|PROCESSING|TRANSACTION|SERVICE|PLATFORM) )?(FEE|FEES|CHARGE|CHARGES)( IF ANY)?\M',
            ' ', 'g') AS d
    )
    SELECT d !~ '\m(REFUND|REVERSAL|REVERSED|CASHBACK|CHARGEBACK|FEE|FEES|CHARGE|CHARGES|INTEREST|INSURANCE|FAILED|DECLINED|UNSUCCESSFUL)\M|PAYMENT DUE|DUE DATE|WILL BE|SCHEDULED'
      AND d !~ '\m(CREDIT CARD|CREDITCARD|CC) PAYMENT (AT|TO)\M'
      AND (
        d ~ '\m(CREDIT CARD|CREDITCARD|CC) (BILL )?(PAYMENT|REPAYMENT|PMT)\M|\mCCPMT\M'
        OR ((card_account OR d ~ '\m(CREDIT CARD|CREDITCARD|CC)\M') AND (
            (direction = 'debit' AND (
                d ~ '\m(PAYMENT|DEBITED|TOWARDS)\M.*\m(TOWARDS|FOR|TO)\M.*\m(CREDIT CARD|CREDITCARD|CC)\M|\mTOWARDS\M.*\m(CREDIT CARD|CREDITCARD|CC)\M'
                -- "Sent Rs.X from A/C To Tata Payments Credit Card"; not "to MERCHANT using credit card".
                OR d ~ '\m(SENT|PAID|TRANSFERRED)\M.{0,120}\mTO ((?!(USING|VIA|WITH|THROUGH|ON|AT)\M)[A-Z0-9]+ ){0,3}(CREDIT CARD|CREDITCARD)\M'))
            OR (direction = 'credit' AND d ~ '\mPAYMENT\M.*\m(RECEIVED|CREDITED|ACKNOWLEDGED|SETTLED|SETTLEMENT)\M|\m(RECEIVED|CREDITED)\M.*\mPAYMENT\M|\mTHANK YOU FOR (PAYING|YOUR PAYMENT)\M')
        ))
      )
    FROM normalized;
$$;

CREATE OR REPLACE FUNCTION classify_new_card_repayment() RETURNS trigger LANGUAGE plpgsql AS $$
DECLARE
    full_text text := coalesce(NEW.description, '') || ' ' || coalesce(NEW.raw_description, '')
        || CASE WHEN NEW.sms_source IS NOT NULL THEN ' ' || coalesce(NEW.notes, '') ELSE '' END;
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

-- Card-app alert ("HDFC Credit Card bill payment of Rs. X is successful") that
-- duplicates the bank's own debit alert for the same payment.
CREATE OR REPLACE FUNCTION is_card_app_confirmation(t transactions) RETURNS boolean LANGUAGE sql IMMUTABLE AS $$
    SELECT t.sms_source IS NOT NULL AND t.direction = 'debit'
        AND coalesce(t.notes, '') ~* 'credit\s*card\s+bill\s+payment\s+of\s.{0,40}\s(is\s+)?successful'
        AND coalesce(t.notes, '') !~* '\m(from\s+\S+\s+bank|a/c|account)\M';
$$;

CREATE OR REPLACE FUNCTION merge_card_app_confirmation(owner_id uuid, paid numeric, dated date) RETURNS void LANGUAGE plpgsql AS $$
DECLARE app transactions; keeper_ids uuid[];
BEGIN
    PERFORM id FROM users WHERE id = owner_id FOR UPDATE;
    FOR app IN SELECT * FROM transactions t WHERE t.user_id = owner_id AND t.amount = paid
        AND abs(t.value_date - dated) <= 1 AND NOT t.deleted AND NOT t.duplicate_override
        AND is_card_app_confirmation(t)
    LOOP
        SELECT array_agg(k.id) INTO keeper_ids FROM transactions k
        WHERE k.user_id = owner_id AND k.id <> app.id AND NOT k.deleted AND k.direction = 'debit'
          AND k.amount = app.amount AND k.is_transfer AND k.sms_source IS NOT NULL
          AND abs(k.value_date - app.value_date) <= 1 AND NOT is_card_app_confirmation(k)
          AND is_card_repayment(coalesce(k.notes, '') || ' ' || k.description, 'debit', false);
        IF cardinality(keeper_ids) = 1 THEN
            UPDATE transactions SET duplicate_of = keeper_ids[1], deleted = true,
                duplicate_reason = 'card_confirmation', is_transfer = true,
                rev = rev + 1, version = version + 1, updated_at = now() WHERE id = app.id;
        END IF;
    END LOOP;
END;
$$;

CREATE OR REPLACE FUNCTION merge_card_app_confirmation_trg() RETURNS trigger LANGUAGE plpgsql AS $$
BEGIN
    PERFORM merge_card_app_confirmation(NEW.user_id, NEW.amount, NEW.value_date);
    RETURN NEW;
END;
$$;
CREATE CONSTRAINT TRIGGER transaction_card_app_merge AFTER INSERT ON transactions
DEFERRABLE INITIALLY DEFERRED FOR EACH ROW
WHEN (NEW.direction = 'debit' AND NEW.is_transfer AND NOT NEW.deleted AND NEW.sms_source IS NOT NULL)
EXECUTE FUNCTION merge_card_app_confirmation_trg();

-- One-time repair of existing SMS rows (respects explicit user transfer decisions).
ALTER TABLE transactions NO FORCE ROW LEVEL SECURITY;
UPDATE transactions SET is_transfer = true, version = version + 1, rev = rev + 1, updated_at = now()
WHERE NOT is_transfer AND NOT deleted AND NOT transfer_override AND sms_source IS NOT NULL
  AND is_card_repayment(coalesce(notes, '') || ' ' || description, direction, bank = 'GENERIC_CC');
SELECT merge_card_app_confirmation(user_id, amount, value_date)
FROM (SELECT DISTINCT user_id, amount, value_date FROM transactions t
      WHERE NOT deleted AND is_card_app_confirmation(t)) c;
ALTER TABLE transactions FORCE ROW LEVEL SECURITY;
