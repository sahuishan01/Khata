use axum::{
    extract::{Multipart, State},
    Json,
};
use serde::{Deserialize, Serialize};
use sha2::{Digest, Sha256};

use crate::{audit, auth::middleware::CurrentUser, error::AppError, AppState};

use super::{
    detect::{detect_bank, detect_file_kind},
    models::UploadResponse,
    normalize::normalize,
    parse::parse_file_safe,
    profiles::registry,
    store::store_transactions,
};

// ── Upload validation ──────────────────────────────────────────────────────────

const MAX_UPLOAD_SIZE: usize = 10 * 1024 * 1024;
const ALLOWED_EXTENSIONS: [&str; 4] = ["csv", "xls", "xlsx", "pdf"];

fn validate_upload(filename: &str, bytes: &[u8]) -> Result<(), AppError> {
    if bytes.len() > MAX_UPLOAD_SIZE {
        return Err(AppError::BadRequest(format!(
            "File too large: {} bytes (maximum {})",
            bytes.len(),
            MAX_UPLOAD_SIZE
        )));
    }

    let ext = filename
        .rsplit('.')
        .next()
        .unwrap_or("")
        .to_lowercase();
    if !ALLOWED_EXTENSIONS.contains(&ext.as_str()) {
        return Err(AppError::BadRequest(format!(
            "Unsupported file extension: .{} (allowed: .csv, .xls, .xlsx, .pdf)",
            ext
        )));
    }

    match ext.as_str() {
        "pdf" => {
            if bytes.len() < 4 || &bytes[..4] != b"%PDF" {
                return Err(AppError::BadRequest(
                    "Invalid PDF file: missing %PDF header".into(),
                ));
            }
        }
        "xlsx" => {
            if bytes.len() < 4 || bytes[..4] != [0x50, 0x4B, 0x03, 0x04] {
                return Err(AppError::BadRequest(
                    "Invalid XLSX file: missing PK zip header (0x50 0x4B 0x03 0x04)".into(),
                ));
            }
        }
        "xls" => {
            if bytes.len() < 4 || bytes[..4] != [0xD0, 0xCF, 0x11, 0xE0] {
                return Err(AppError::BadRequest(
                    "Invalid XLS file: missing DCF header (0xD0 0xCF 0x11 0xE0)".into(),
                ));
            }
        }
        "csv" => {
            // No magic bytes for CSV – rely on extension validation
        }
        _ => unreachable!(), // validated above
    }

    Ok(())
}

// ── Upload ────────────────────────────────────────────────────────────────────

pub async fn upload_handler(
    State(state): State<AppState>,
    CurrentUser(user_id): CurrentUser,
    mut multipart: Multipart,
) -> Result<Json<UploadResponse>, AppError> {
    let profiles = registry();

    // Collect the multipart fields: one file plus optional `password` /
    // `save_password` text fields for encrypted statements.
    let mut filename = String::new();
    let mut raw: Vec<u8> = Vec::new();
    let mut password: Option<String> = None;
    let mut save_password = false;

    while let Some(field) = multipart.next_field().await? {
        let name = field.name().map(str::to_string);
        let file_name = field.file_name().map(str::to_string);
        match name.as_deref() {
            Some("password") => password = Some(field.text().await?),
            Some("save_password") => {
                save_password = matches!(field.text().await?.as_str(), "true" | "1" | "on")
            }
            _ => {
                filename = file_name.unwrap_or_else(|| "upload".to_string());
                raw = field.bytes().await?.to_vec();
            }
        }
    }

    let password = password.filter(|p| !p.trim().is_empty());

    if raw.is_empty() {
        return Err(AppError::BadRequest("No file in upload".into()));
    }

    validate_upload(&filename, &raw)?;

    let kind = detect_file_kind(&filename);

    {
        // Transparently decrypt password-protected statement PDFs. Try, in order:
        // a password supplied with this upload, then the user's stored one.
        let bytes: std::borrow::Cow<'_, [u8]> = if kind == super::detect::FileKind::Pdf
            && super::email::pdf_decrypt::is_encrypted(&raw)
        {
            let stored_pw: Option<String> = {
                let row: Option<(String,)> = sqlx::query_as(
                    "SELECT encrypted_pdf_password FROM user_email_configs \
                     WHERE user_id = $1 AND encrypted_pdf_password IS NOT NULL AND encrypted_pdf_password <> ''",
                )
                .bind(user_id)
                .fetch_optional(&state.db)
                .await?;
                match row {
                    Some((enc,)) => Some(
                        super::crypto::decrypt_credential(
                            &enc, &state.config.jwt_secret, &user_id.to_string(),
                        )
                        .map_err(|_| AppError::BadRequest("Could not read stored statement password".into()))?,
                    ),
                    None => None,
                }
            };

            let candidates: Vec<(String, bool)> = password
                .iter()
                .cloned()
                .map(|p| (p, true))
                .chain(stored_pw.into_iter().map(|p| (p, false)))
                .collect();

            if candidates.is_empty() {
                return Err(AppError::UploadPassword { incorrect: false });
            }

            let mut decrypted: Option<(Vec<u8>, String)> = None;
            for (pw, _) in &candidates {
                if let Ok(plain) = super::email::pdf_decrypt::decrypt_pdf(&raw, pw) {
                    decrypted = Some((plain, pw.clone()));
                    break;
                }
            }
            let (plain, working_pw) = decrypted
                .ok_or(AppError::UploadPassword { incorrect: true })?;

            // Persist the password for next time (uploads + email sync) when asked.
            if save_password {
                if let Ok(enc) = super::crypto::encrypt_credential(
                    &working_pw, &state.config.jwt_secret, &user_id.to_string(),
                ) {
                    let _ = sqlx::query(
                        "UPDATE user_email_configs SET encrypted_pdf_password = $1 WHERE user_id = $2",
                    )
                    .bind(&enc)
                    .bind(user_id)
                    .execute(&state.db)
                    .await;
                }
            }

            std::borrow::Cow::Owned(plain)
        } else {
            std::borrow::Cow::Borrowed(&raw[..])
        };

        let sha = hex::encode(Sha256::digest(bytes.as_ref()));

        let mut tx = state.db.begin().await?;
        crate::db::set_current_user(&mut *tx, user_id).await?;

        // First pass: cheap text-only hint for bank detection. For PDFs this
        // avoids running the full coordinate pipeline twice.
        let file_hint = match kind {
            super::detect::FileKind::Pdf => {
                crate::ingest::pdf::extract_text(bytes.as_ref()).to_lowercase()
            }
            _ => {
                let (_, _, h, _) =
                    parse_file_safe(bytes.as_ref(), kind.clone(), profiles.last().unwrap())
                        .map_err(|e| AppError::BadRequest(e.to_string()))?;
                h
            }
        };

        let profile = detect_bank(&profiles, &file_hint);

        // Second pass: correct profile
        let (raw_rows, _, _, low_conf) = parse_file_safe(bytes.as_ref(), kind, profile)
            .map_err(|e| AppError::BadRequest(e.to_string()))?;
        let warnings: Vec<String> = low_conf.into_iter().collect();

        let rows_parsed = raw_rows.len();
        if rows_parsed == 0 {
            tx.rollback().await?;
            return Err(AppError::BadRequest("No transaction rows found in file".into()));
        }

        let (stmt_id,): (uuid::Uuid,) = sqlx::query_as(
            "INSERT INTO statements (user_id, bank, file_name, file_sha256, row_count) \
             VALUES ($1,$2,$3,$4,$5) RETURNING id",
        )
        .bind(user_id)
        .bind(profile.name)
        .bind(&filename)
        .bind(&sha)
        .bind(rows_parsed as i32)
        .fetch_one(&mut *tx)
        .await?;

        tx.commit().await?;

        let source_rows: Vec<super::models::SourceRowPreview> = raw_rows
            .iter()
            .map(|r| super::models::SourceRowPreview {
                txn_date: r.txn_date.clone(),
                description: r.description.clone(),
                debit: r.debit,
                credit: r.credit,
                balance: r.balance,
            })
            .collect();

        let txns = normalize(raw_rows, user_id, stmt_id, profile, "default");
        let normalized = txns.len();

        if normalized == 0 {
            return Ok(Json(UploadResponse {
                bank_detected: profile.name.to_string(),
                rows_parsed,
                normalized: 0,
                inserted: 0,
                skipped_duplicates: 0,
                warnings: warnings.clone(),
                transactions: Vec::new(),
                source_rows,
            }));
        }

        let (inserted, skipped_duplicates, stored_infos) =
            store_transactions(&state.db, user_id, &txns).await?;

        Ok(Json(UploadResponse {
            bank_detected: profile.name.to_string(),
            rows_parsed,
            normalized,
            inserted,
            skipped_duplicates,
            warnings,
            transactions: txns
                .iter()
                .zip(stored_infos.iter())
                .map(|(t, s)| super::models::ParsedTxnPreview {
                    id: Some(s.id.to_string()),
                    txn_date: t.txn_date.to_string(),
                    description: t.description.clone(),
                    amount: t.amount.to_string().parse::<f64>().unwrap_or(0.0),
                    direction: t.direction.clone(),
                    is_transfer: s.is_transfer,
                    bank_ref: t.bank_ref.clone(),
                })
                .collect(),
            source_rows,
        }))
    }
}

// ── Debug headers ─────────────────────────────────────────────────────────────

#[derive(Serialize)]
pub struct DebugHeadersResponse {
    pub filename: String,
    pub bank_detected: String,
    pub header_row: Vec<String>,
    pub first_data_rows: Vec<Vec<String>>,
    pub col_map: serde_json::Value,
    pub sample_normalized: usize,
}

pub async fn debug_headers_handler(
    _: CurrentUser,
    mut multipart: Multipart,
) -> Result<Json<DebugHeadersResponse>, AppError> {
    let profiles = registry();

    // Only the first field is inspected; the handler returns after it.
    if let Some(field) = multipart.next_field().await? {
        let filename = field.file_name().unwrap_or("upload").to_string();
        let bytes = field.bytes().await?;

        validate_upload(&filename, &bytes)?;

        let kind = detect_file_kind(&filename);

        let file_hint = match kind {
            super::detect::FileKind::Pdf => {
                crate::ingest::pdf::extract_text(bytes.as_ref()).to_lowercase()
            }
            _ => {
                let (_, _, h, _) =
                    parse_file_safe(bytes.as_ref(), kind.clone(), profiles.last().unwrap())
                        .map_err(|e| AppError::BadRequest(e.to_string()))?;
                h
            }
        };

        let profile = detect_bank(&profiles, &file_hint);

        let (raw_rows, headers, _, _) = parse_file_safe(bytes.as_ref(), kind, profile)
            .map_err(|e| AppError::BadRequest(e.to_string()))?;

        let col = |aliases: &[&str]| -> serde_json::Value {
            for a in aliases {
                if let Some(i) = headers.iter().position(|h| h.contains(a)) {
                    return serde_json::json!({ "alias": a, "col_index": i, "header": &headers[i] });
                }
            }
            serde_json::json!(null)
        };

        let col_map = serde_json::json!({
            "txn_date":    col(profile.txn_date_aliases),
            "value_date":  col(profile.value_date_aliases),
            "description": col(profile.description_aliases),
            "debit":       col(profile.debit_aliases),
            "credit":      col(profile.credit_aliases),
            "balance":     col(profile.balance_aliases),
            "ref":         col(profile.ref_aliases),
        });

        let first_data_rows: Vec<Vec<String>> = raw_rows.iter().take(5)
            .map(|r| vec![
                r.txn_date.clone(),
                r.description.clone(),
                r.debit.map(|d| d.to_string()).unwrap_or_default(),
                r.credit.map(|c| c.to_string()).unwrap_or_default(),
            ])
            .collect();

        use uuid::Uuid;
        let sample_normalized =
            normalize(raw_rows, Uuid::nil(), Uuid::nil(), profile, "").len();

        return Ok(Json(DebugHeadersResponse {
            filename,
            bank_detected: profile.name.to_string(),
            header_row: headers,
            first_data_rows,
            col_map,
            sample_normalized,
        }));
    }
    Err(AppError::BadRequest("no file".into()))
}

#[derive(Deserialize)]
pub struct ClearDataReq {
    pub confirm: bool,
}

pub async fn clear_all_data_handler(
    State(state): State<AppState>,
    CurrentUser(user_id): CurrentUser,
    Json(req): Json<ClearDataReq>,
) -> Result<Json<serde_json::Value>, AppError> {
    if !req.confirm {
        return Err(AppError::BadRequest("confirm must be true".into()));
    }

    let mut tx = state.db.begin().await?;
    crate::db::set_current_user(&mut *tx, user_id).await?;

    let deleted = sqlx::query("DELETE FROM transactions WHERE user_id = $1")
        .bind(user_id)
        .execute(&mut *tx)
        .await
        .map_err(|_| AppError::BadRequest("Failed to delete transactions".into()))?;

    sqlx::query("DELETE FROM statements WHERE user_id = $1")
        .bind(user_id)
        .execute(&mut *tx)
        .await
        .map_err(|_| AppError::BadRequest("Failed to delete statements".into()))?;

    sqlx::query("DELETE FROM chat_messages WHERE user_id = $1")
        .bind(user_id)
        .execute(&mut *tx)
        .await
        .ok();

    // NB: deliberately does NOT bump `token_version`. Wiping your own
    // transactions is a data action, not a credential one — bumping it
    // invalidated every in-flight JWT and 401'd the user out of their own
    // session with no explanation. Token invalidation belongs with password
    // change / reset, which already do it.

    tx.commit().await?;

    audit::log_audit(
        &state.db,
        user_id,
        "clear_all_data",
        Some(serde_json::json!({"deleted_transactions": deleted.rows_affected()})),
    ).await;

    Ok(Json(serde_json::json!({
        "message": "All data cleared",
        "deleted_transactions": deleted.rows_affected()
    })))
}

#[cfg(test)]
mod tests {
    use super::*;
    use sqlx::PgPool;
    use std::sync::{Arc, Mutex};

    fn app_state(pool: &PgPool) -> AppState {
        AppState {
            db: pool.clone(),
            db_ro: pool.clone(),
            config: Arc::new(crate::config::Config {
                database_url: String::new(),
                ro_database_url: String::new(),
                jwt_secret: "test-secret-32-chars-min-aaaaaaaaaa".into(),
                claude_bin: "claude".into(),
                bind_addr: "127.0.0.1:0".into(),
                cors_origins: vec![],
                cookie_secure: true,
                allow_remote_setup: false,
                email_sync_poll_secs: 0,
                email_sync_max_messages: 200,
                email_sync_max_attach_bytes: 15 * 1024 * 1024,
                pdfium_lib_path: None,
            }),
            chat_ratelimit: Arc::new(Mutex::new(std::collections::HashMap::new())),
            login_attempts: Arc::new(Mutex::new(std::collections::HashMap::new())),
        }
    }

    async fn seed_user(pool: &PgPool) -> uuid::Uuid {
        let id = uuid::Uuid::new_v4();
        sqlx::query(
            "INSERT INTO users (id, email, password_hash, role) VALUES ($1,$2,'x','admin')",
        )
        .bind(id)
        .bind(format!("{id}@example.com"))
        .execute(pool)
        .await
        .unwrap();
        id
    }

    /// Clearing your own data is not a credential event: it must not bump
    /// `token_version`, which would 401 every in-flight client token and log the
    /// user out of their own session with no explanation.
    #[sqlx::test(migrations = "./migrations")]
    async fn clear_all_data_keeps_the_session_valid(pool: PgPool) {
        let user_id = seed_user(&pool).await;
        let before: (i32,) = sqlx::query_as("SELECT token_version FROM users WHERE id = $1")
            .bind(user_id)
            .fetch_one(&pool)
            .await
            .unwrap();

        clear_all_data_handler(
            axum::extract::State(app_state(&pool)),
            CurrentUser(user_id),
            axum::Json(ClearDataReq { confirm: true }),
        )
        .await
        .expect("clear must succeed");

        let after: (i32,) = sqlx::query_as("SELECT token_version FROM users WHERE id = $1")
            .bind(user_id)
            .fetch_one(&pool)
            .await
            .unwrap();
        assert_eq!(
            before.0, after.0,
            "clear_all_data bumped token_version and logged the user out"
        );
    }
}
