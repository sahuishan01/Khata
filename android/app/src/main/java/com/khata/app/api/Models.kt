package com.khata.app.api

import com.google.gson.annotations.SerializedName

data class AuthResponse(
    val token: String,
    @SerializedName("must_reset_password") val mustResetPassword: Boolean = false
)
data class MeResponse(val id: String, val email: String, val role: String, @SerializedName("must_reset_password") val mustResetPassword: Boolean = false)
data class SetupStatusResponse(@SerializedName("setup_required") val setupRequired: Boolean)
data class UserResponse(val id: String, val email: String, val role: String)

data class DashboardStats(
    @SerializedName("total_spent") val totalSpent: Double,
    @SerializedName("total_earned") val totalEarned: Double,
    @SerializedName("total_invested") val totalInvested: Double,
    val net: Double,
    val monthly: List<MonthBucket>,
    @SerializedName("top_debits") val topDebits: List<TopMerchant>
)

data class MonthBucket(val month: String, val spent: Double, val earned: Double)
data class TopMerchant(val description: String, val total: Double)

data class AnalysisStats(
    @SerializedName("category_breakdown") val categoryBreakdown: List<CategoryBucket>,
    @SerializedName("savings_rate_pct") val savingsRatePct: Double,
    @SerializedName("avg_daily_spend") val avgDailySpend: Double,
    @SerializedName("month_comparison") val monthComparison: MonthComparison,
    @SerializedName("largest_expense") val largestExpense: LargestExpense?,
    @SerializedName("total_transactions") val totalTransactions: Int,
    @SerializedName("total_invested") val totalInvested: Double
)

data class CategoryBucket(val category: String, val amount: Double, @SerializedName("txn_count") val txnCount: Int, val pct: Double)
data class MonthComparison(@SerializedName("this_month") val thisMonth: Double, @SerializedName("last_month") val lastMonth: Double, @SerializedName("change_pct") val changePct: Double)
data class LargestExpense(val description: String, val amount: Double, @SerializedName("value_date") val valueDate: String)

data class TxnListResponse(val data: List<TxnRow>, val total: Int, val page: Int, @SerializedName("per_page") val perPage: Int)
data class TxnRow(
    val id: String, @SerializedName("value_date") val valueDate: String,
    val description: String, val amount: Double, val direction: String,
    val category: String, val bank: String,
    @SerializedName("is_transfer") val isTransfer: Boolean,
    val notes: String,
    @SerializedName("client_id") val clientId: String? = null,
    val rev: Long = 0,
    @SerializedName("base_rev") val baseRev: Long = 0,
    val deleted: Boolean = false,
    @SerializedName("possible_duplicate") val possibleDuplicate: Boolean = false,
    @SerializedName("sms_source") val smsSource: com.khata.app.sms.SmsSource? = null,
    @SerializedName("txn_date") val txnDate: String = valueDate,
    @SerializedName("bank_ref") val bankRef: String? = null,
    val balance: Double? = null,
)

data class ChatHistoryResponse(val id: String, val role: String, val content: String, @SerializedName("sql_used") val sqlUsed: String?)
data class ChatAskRequest(val question: String)
data class ChatAskResponse(val answer: String, @SerializedName("sql_used") val sqlUsed: String)
data class MessageResponse(val message: String)

// Categories
data class Category(val id: String, val name: String, @SerializedName("txn_type") val txnType: String, val color: String, val description: String)
data class CreateCategoryReq(val name: String, @SerializedName("txn_type") val txnType: String, val color: String? = null, val description: String? = null)

// Accounts
data class UserAccount(val id: String, val label: String, val identifier: String)
data class CreateAccountReq(val label: String, val identifier: String)

// Rules
data class CategoryRule(val id: String, val pattern: String, val category: String)
data class CreateRuleReq(val pattern: String, val category: String)

// Budgets
data class Budget(val id: String, val category: String, @SerializedName("monthly_limit") val monthlyLimit: Double)
data class BudgetStatus(val category: String, @SerializedName("monthly_limit") val monthlyLimit: Double, val spent: Double, val pct: Double)
data class CreateBudgetReq(val category: String, @SerializedName("monthly_limit") val monthlyLimit: Double)

// Portfolio
data class PortfolioAsset(val id: String, val name: String, @SerializedName("asset_type") val assetType: String, val value: Double)
data class PortfolioLiability(val id: String, val name: String, @SerializedName("liability_type") val liabilityType: String, val value: Double)
data class NetWorthSnapshot(
    @SerializedName("total_assets") val totalAssets: Double,
    @SerializedName("total_liabilities") val totalLiabilities: Double,
    @SerializedName("net_worth") val netWorth: Double,
    val assets: List<PortfolioAsset>,
    val liabilities: List<PortfolioLiability>
)

// Manual transaction
data class CreateTxnReq(
    @SerializedName("txn_date") val txnDate: String,
    @SerializedName("value_date") val valueDate: String,
    val description: String, val amount: Double, val direction: String,
    val category: String, @SerializedName("bank_ref") val bankRef: String?,
    val notes: String?
)

// Transfer / Investment toggles
data class ToggleTransferReq(@SerializedName("is_transfer") val isTransfer: Boolean)
data class UpdateNotesReq(val notes: String)
data class UpdateDescriptionReq(val description: String)

data class UpdateTxnReq(
    @SerializedName("base_rev") val baseRev: Long,
    @SerializedName("txn_date") val txnDate: String,
    @SerializedName("value_date") val valueDate: String,
    val description: String,
    val amount: Double,
    val direction: String,
    val category: String,
    val bank: String,
    // Empty clears the reference; Gson deliberately omits null fields.
    @SerializedName("bank_ref") val bankRef: String,
    val balance: Double?,
    @SerializedName("is_transfer") val isTransfer: Boolean,
    val notes: String,
    @SerializedName("payment_method") val paymentMethod: String? = null,
)

// Sync models
data class SyncPullResponse(
    val txns: List<TxnRow>,
    @SerializedName("new_rev") val newRev: Long,
    @SerializedName("has_more") val hasMore: Boolean,
)

data class SyncPushOp(
    @SerializedName("client_id") val clientId: String,
    @SerializedName("base_rev") val baseRev: Long,
    val amount: Double? = null,
    val direction: String? = null,
    val description: String? = null,
    val category: String? = null,
    val bank: String? = null,
    @SerializedName("bank_ref") val bankRef: String? = null,
    @SerializedName("txn_date") val txnDate: String? = null,
    @SerializedName("value_date") val valueDate: String? = null,
    val notes: String? = null,
    @SerializedName("is_transfer") val isTransfer: Boolean = false,
    val deleted: Boolean = false,
    @SerializedName("sms_source") val smsSource: com.khata.app.sms.SmsSource? = null,
)

data class SyncPushResult(
    val accepted: List<SyncAccepted>,
    val conflicts: List<SyncConflictDetail>,
)

data class SyncAccepted(
    @SerializedName("client_id") val clientId: String,
    @SerializedName("server_rev") val serverRev: Long,
)

data class SyncConflictDetail(
    @SerializedName("client_id") val clientId: String,
    @SerializedName("base_rev") val baseRev: Long,
    @SerializedName("server_rev") val serverRev: Long,
    @SerializedName("server_txn") val serverTxn: TxnRow,
    @SerializedName("local_txn") val localTxn: Any? = null,
)

fun TxnRow.toLocal() = com.khata.app.data.LocalTransaction(
    id = this.id,
    clientId = this.clientId ?: this.id,
    description = this.description,
    amount = this.amount,
    direction = this.direction,
    category = this.category,
    txnDate = this.txnDate,
    valueDate = this.valueDate.toString(),
    bank = this.bank,
    bankRef = this.bankRef.orEmpty(),
    notes = this.notes,
    balance = this.balance,
    isTransfer = this.isTransfer,
    rev = this.rev,
    baseRev = this.rev,
    deleted = this.deleted,
    smsSource = this.smsSource?.let { com.google.gson.Gson().toJson(it) },
)

data class ParsedTxnPreview(
    val id: String? = null,
    @SerializedName("txn_date") val txnDate: String = "",
    val description: String = "",
    val amount: Double = 0.0,
    val direction: String = "debit",
    @SerializedName("is_transfer") val isTransfer: Boolean = false,
    @SerializedName("bank_ref") val bankRef: String? = null,
)

data class SourceRowPreview(
    @SerializedName("txn_date") val txnDate: String = "",
    val description: String = "",
    val debit: Double? = null,
    val credit: Double? = null,
    val balance: Double? = null,
)

data class UploadStatementResponse(
    @SerializedName("bank_detected") val bankDetected: String = "",
    @SerializedName("rows_parsed") val rowsParsed: Int = 0,
    val normalized: Int = 0,
    val inserted: Int = 0,
    @SerializedName("skipped_duplicates") val skippedDuplicates: Int = 0,
    val warnings: List<String> = emptyList(),
    val transactions: List<ParsedTxnPreview> = emptyList(),
    @SerializedName("source_rows") val sourceRows: List<SourceRowPreview> = emptyList(),
)

data class UserEmailConfigResponse(
    @SerializedName("email_address") val emailAddress: String,
    @SerializedName("imap_server") val imapServer: String,
    @SerializedName("imap_folder") val imapFolder: String? = null,
    @SerializedName("parse_txn_emails") val parseTxnEmails: Boolean = true,
    @SerializedName("sync_enabled") val syncEnabled: Boolean,
    @SerializedName("last_synced_at") val lastSyncedAt: String? = null,
    @SerializedName("last_error") val lastError: String? = null,
)

data class SaveEmailConfigReq(
    @SerializedName("email_address") val emailAddress: String,
    @SerializedName("app_password") val appPassword: String,
    @SerializedName("pdf_password") val pdfPassword: String? = null,
    @SerializedName("imap_server") val imapServer: String? = "imap.gmail.com:993",
    @SerializedName("imap_folder") val imapFolder: String? = "[Gmail]/All Mail",
    @SerializedName("parse_txn_emails") val parseTxnEmails: Boolean? = true,
    @SerializedName("sync_enabled") val syncEnabled: Boolean? = true,
)

data class EmailSyncError(
    val stage: String? = null,
    val item: String? = null,
    val detail: String? = null,
)

data class EmailSyncRun(
    val id: String,
    @SerializedName("started_at") val startedAt: String,
    @SerializedName("finished_at") val finishedAt: String? = null,
    val status: String,
    val trigger: String,
    val phase: String? = null,
    @SerializedName("messages_total") val messagesTotal: Int? = null,
    @SerializedName("has_more") val hasMore: Boolean = false,
    @SerializedName("updated_at") val updatedAt: String? = null,
    @SerializedName("full_scan") val fullScan: Boolean = false,
    @SerializedName("messages_scanned") val messagesScanned: Int = 0,
    @SerializedName("attachments_seen") val attachmentsSeen: Int = 0,
    @SerializedName("attachments_parsed") val attachmentsParsed: Int = 0,
    @SerializedName("txns_imported") val txnsImported: Int = 0,
    @SerializedName("txns_skipped") val txnsSkipped: Int = 0,
    val errors: List<EmailSyncError> = emptyList(),
    val error: String? = null,
) {
    val isRunning get() = status == "running"
}
