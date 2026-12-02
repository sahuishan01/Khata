use anyhow::Result;
use sqlx::PgPool;
use uuid::Uuid;

use super::{fingerprint::compute_fingerprint, models::NormalizedTxn};

#[derive(Debug, Clone)]
pub struct StoredTxnInfo {
    pub id: Uuid,
    pub is_transfer: bool,
    pub inserted: bool,
}

pub async fn store_transactions(
    pool: &PgPool,
    user_id: Uuid,
    txns: &[NormalizedTxn],
) -> Result<(usize, usize, Vec<StoredTxnInfo>)> {
    if txns.is_empty() {
        return Ok((0, 0, Vec::new()));
    }

    let mut tx = pool.begin().await?;

    // Scope RLS policy to this user for the transaction
    crate::db::set_current_user(&mut *tx, user_id).await?;

    let mut inserted = 0usize;
    let mut skipped = 0usize;
    let mut stored_infos = Vec::with_capacity(txns.len());

    for t in txns {
        let fp = compute_fingerprint(t);
        let row = sqlx::query_as::<_, (Uuid, bool, bool)>(
            r#"INSERT INTO transactions
               (user_id, statement_id, bank, account_label, txn_date, value_date,
                description, raw_description, amount, direction, balance, bank_ref, fingerprint, category)
               VALUES ($1,$2,$3,$4,$5,$6,$7,$8,$9,$10,$11,$12,$13,$14)
               ON CONFLICT (user_id, fingerprint) DO UPDATE
               SET updated_at = transactions.updated_at
               RETURNING id, is_transfer, (xmax = 0) AS inserted"#,
        )
        .bind(t.user_id)
        .bind(t.statement_id)
        .bind(&t.bank)
        .bind(&t.account_label)
        .bind(t.txn_date)
        .bind(t.value_date)
        .bind(&t.description)
        .bind(&t.raw_description)
        .bind(t.amount)
        .bind(&t.direction)
        .bind(t.balance)
        .bind(&t.bank_ref)
        .bind(&fp)
        .bind(&t.category)
        .fetch_one(&mut *tx)
        .await?;

        if row.2 {
            inserted += 1;
        } else {
            skipped += 1;
        }
        stored_infos.push(StoredTxnInfo {
            id: row.0,
            is_transfer: row.1,
            inserted: row.2,
        });
    }

    tx.commit().await?;
    Ok((inserted, skipped, stored_infos))
}

/// Insert a statement record with RLS context set
pub async fn insert_statement(
    pool: &PgPool,
    user_id: Uuid,
    bank: &str,
    file_name: &str,
    file_sha256: &str,
    row_count: i32,
) -> Result<Uuid> {
    let mut tx = pool.begin().await?;
    crate::db::set_current_user(&mut *tx, user_id).await?;

    let (stmt_id,): (Uuid,) = sqlx::query_as(
        "INSERT INTO statements (user_id, bank, file_name, file_sha256, row_count) VALUES ($1,$2,$3,$4,$5) RETURNING id",
    )
    .bind(user_id)
    .bind(bank)
    .bind(file_name)
    .bind(file_sha256)
    .bind(row_count)
    .fetch_one(&mut *tx)
    .await?;

    tx.commit().await?;
    Ok(stmt_id)
}

#[cfg(test)]
mod tests {
    use super::*;
    use chrono::NaiveDate;
    use sqlx::PgPool;
    use uuid::Uuid;

    use crate::ingest::models::NormalizedTxn;

    fn make_txn(user_id: Uuid, stmt_id: Uuid) -> NormalizedTxn {
        NormalizedTxn {
            user_id,
            statement_id: stmt_id,
            bank: "HDFC".into(),
            account_label: "XX1234".into(),
            txn_date: NaiveDate::from_ymd_opt(2024, 3, 1).unwrap(),
            value_date: NaiveDate::from_ymd_opt(2024, 3, 1).unwrap(),
            description: "UPI/AMAZON".into(),
            raw_description: "UPI/AMAZON/xyz123".into(),
            amount: 500.0,
            direction: "debit".into(),
            balance: Some(10000.0),
            bank_ref: None,
            category: "Shopping".into(),
        }
    }

    #[sqlx::test(migrations = "./migrations")]
    async fn dedup_same_txn(pool: PgPool) {
        // Users table has no RLS — insert directly
        let (user_id,): (Uuid,) = sqlx::query_as(
            "INSERT INTO users (email, password_hash) VALUES ('a@b.com','x') RETURNING id",
        )
        .fetch_one(&pool)
        .await
        .unwrap();

        let stmt_id = insert_statement(&pool, user_id, "HDFC", "f.csv", "abc123", 1)
            .await
            .unwrap();

        let txns = vec![make_txn(user_id, stmt_id)];

        let (ins1, skip1, infos1) = store_transactions(&pool, user_id, &txns).await.unwrap();
        assert_eq!(ins1, 1, "first insert should add 1 row");
        assert_eq!(skip1, 0);
        assert_eq!(infos1.len(), 1);
        assert_eq!(infos1[0].inserted, true);

        // Re-store identical transactions (simulate overlapping re-upload)
        let (ins2, skip2, infos2) = store_transactions(&pool, user_id, &txns).await.unwrap();
        assert_eq!(ins2, 0, "duplicate must be skipped");
        assert_eq!(skip2, 1);
        assert_eq!(infos2.len(), 1);
        assert_eq!(infos2[0].inserted, false);
    }

    #[sqlx::test(migrations = "./migrations")]
    async fn db_trigger_classifies_cc_bill_settlements(pool: PgPool) {
        let (user_id,): (Uuid,) = sqlx::query_as(
            "INSERT INTO users (email, password_hash) VALUES ('cc@b.com','x') RETURNING id",
        )
        .fetch_one(&pool)
        .await
        .unwrap();
        let stmt_id = insert_statement(&pool, user_id, "GENERIC_CC", "cc.pdf", "cc123", 1)
            .await
            .unwrap();

        sqlx::query("INSERT INTO user_accounts (user_id, label, identifier) VALUES ($1, 'Savings 2', '9876543210')")
            .bind(user_id)
            .execute(&pool)
            .await
            .unwrap();

        let cases = vec![
            ("GENERIC_CC", "credit", "PAYMENT RECEIVED - THANK YOU", "Miscellaneous", true),
            ("GENERIC_CC", "credit", "CRED payment", "Miscellaneous", true),
            ("GENERIC_CC", "credit", "Refund from Swiggy", "Refund", false),
            ("GENERIC_CC", "credit", "Cashback received", "Refund", false),
            ("HDFC", "debit", "UPI/CRED/123456789/payto", "Miscellaneous", true),
            ("HDFC", "debit", "ACH D- CRED CLUB PVT LTD", "Miscellaneous", true),
            ("HDFC", "debit", "HDFC CREDIT CARD PAYMENT", "Miscellaneous", true),
            ("HDFC", "debit", "AUTOPAY HDFC CC", "Miscellaneous", true),
            ("HDFC", "debit", "BILLDESK CC PAYMENT", "Miscellaneous", true),
            ("HDFC", "debit", "UPI/SELF TRANSFER TO KOTAK", "Transfer", true),
            ("HDFC", "debit", "NEFT TO 9876543210", "Miscellaneous", true),
            ("HDFC", "debit", "Credit card payment at AMAZON", "Shopping", false),
            ("HDFC", "debit", "Credit card annual fees", "Subscriptions", false),
            ("HDFC", "debit", "Swiggy food order", "Food & Dining", false),
        ];

        let txns: Vec<NormalizedTxn> = cases
            .iter()
            .enumerate()
            .map(|(i, (bank, dir, desc, cat, _))| NormalizedTxn {
                user_id,
                statement_id: stmt_id,
                bank: (*bank).into(),
                account_label: "XX1234".into(),
                txn_date: NaiveDate::from_ymd_opt(2024, 3, 1 + i as u32).unwrap(),
                value_date: NaiveDate::from_ymd_opt(2024, 3, 1 + i as u32).unwrap(),
                description: (*desc).into(),
                raw_description: (*desc).into(),
                amount: 500.0 + i as f64,
                direction: (*dir).into(),
                balance: None,
                bank_ref: None,
                category: (*cat).into(),
            })
            .collect();

        let (_, _, infos) = store_transactions(&pool, user_id, &txns).await.unwrap();
        for ((_, dir, desc, _, expected), info) in cases.iter().zip(infos.iter()) {
            assert_eq!(info.is_transfer, *expected, "case ({dir}, {desc})");
        }
    }
}
