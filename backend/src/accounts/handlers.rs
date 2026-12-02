use axum::{
    extract::{Path, State},
    Json,
};
use uuid::Uuid;

use crate::{auth, auth::middleware::CurrentUser, error::AppError, AppState};

use super::models::*;

pub async fn list_accounts(
    State(state): State<AppState>,
    CurrentUser(user_id): CurrentUser,
) -> Result<Json<Vec<UserAccount>>, AppError> {
    let rows = sqlx::query_as::<_, UserAccount>(
        "SELECT id, user_id, label, identifier FROM user_accounts WHERE user_id = $1 ORDER BY label",
    )
    .bind(user_id)
    .fetch_all(&state.db)
    .await
    .map_err(|_| AppError::BadRequest("Failed to fetch accounts".into()))?;

    Ok(Json(rows))
}

pub async fn create_account(
    State(state): State<AppState>,
    CurrentUser(user_id): CurrentUser,
    Json(req): Json<CreateAccountReq>,
) -> Result<Json<UserAccount>, AppError> {
    if req.label.trim().is_empty() || req.identifier.trim().is_empty() {
        return Err(AppError::BadRequest("Label and identifier are required".into()));
    }

    let identifier = req.identifier.trim();
    let mut tx = state.db.begin().await?;
    crate::db::set_current_user(&mut *tx, user_id).await?;

    let account = sqlx::query_as::<_, UserAccount>(
        "INSERT INTO user_accounts (user_id, label, identifier) VALUES ($1, $2, $3) RETURNING id, user_id, label, identifier",
    )
    .bind(user_id)
    .bind(req.label.trim())
    .bind(identifier)
    .fetch_one(&mut *tx)
    .await
    .map_err(|e| {
        if let sqlx::Error::Database(ref db) = e {
            if db.code().as_deref() == Some("23505") {
                return AppError::Conflict("This identifier already exists".into());
            }
        }
        AppError::BadRequest("Failed to create account".into())
    })?;

    if identifier.chars().count() >= 3 {
        sqlx::query(
            "UPDATE transactions SET is_transfer = true, version = version + 1, rev = rev + 1, updated_at = NOW() \
             WHERE user_id = $1 AND NOT deleted AND NOT is_transfer AND NOT transfer_override \
               AND position(upper($2) IN upper(description || ' ' || raw_description)) > 0",
        )
        .bind(user_id)
        .bind(identifier)
        .execute(&mut *tx)
        .await
        .map_err(|_| AppError::BadRequest("Failed to backfill account transfers".into()))?;
    }

    tx.commit().await?;

    Ok(Json(account))
}

pub async fn delete_account(
    State(state): State<AppState>,
    CurrentUser(user_id): CurrentUser,
    Path(account_id): Path<Uuid>,
) -> Result<Json<serde_json::Value>, AppError> {
    auth::verify_ownership(&state.db, account_id, user_id, auth::OwnedTable::UserAccounts).await?;

    sqlx::query("DELETE FROM user_accounts WHERE id = $1")
        .bind(account_id)
        .execute(&state.db)
        .await
        .map_err(|_| AppError::BadRequest("Failed to delete account".into()))?;

    Ok(Json(serde_json::json!({ "message": "Account deleted" })))
}
