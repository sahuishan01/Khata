package com.khata.app.ui.transactions

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.khata.app.api.TxnListResponse
import com.khata.app.api.TxnRow
import com.khata.app.api.UpdateTxnReq
import com.khata.app.viewmodel.TxnFilter
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import com.khata.app.util.formatDate
import com.khata.app.util.formatINR
import com.khata.app.ui.theme.KhataColors

data class DatePreset(val label: String, val from: String?, val to: String?)

private val presets = listOf(
    DatePreset("All time", null, null),
    DatePreset("This week", getDateRange("week").first, getDateRange("week").second),
    DatePreset("This month", getDateRange("month").first, getDateRange("month").second),
    DatePreset("This quarter", getDateRange("quarter").first, getDateRange("quarter").second),
    DatePreset("This year", getDateRange("year").first, getDateRange("year").second),
    DatePreset("Custom", null, null),
)

private fun getDateRange(preset: String): Pair<String?, String?> {
    val today = LocalDate.now()
    val fmt = DateTimeFormatter.ISO_LOCAL_DATE
    return when (preset) {
        "week" -> {
            val start = today.with(java.time.DayOfWeek.MONDAY)
            Pair(start.format(fmt), today.format(fmt))
        }
        "month" -> Pair(today.withDayOfMonth(1).format(fmt), today.format(fmt))
        "quarter" -> {
            val qStart = today.withMonth(((today.monthValue - 1) / 3) * 3 + 1).withDayOfMonth(1)
            Pair(qStart.format(fmt), today.format(fmt))
        }
        "year" -> Pair(today.withDayOfYear(1).format(fmt), today.format(fmt))
        else -> Pair(null, null)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TransactionsScreen(
    txnState: TxnListResponse?,
    categories: List<String>,
    isLoading: Boolean,
    error: String?,
    isLoadingMore: Boolean = false,
    hasMore: Boolean = false,
    moreError: String? = null,
    onLoadMore: () -> Unit = {},
    filter: TxnFilter = TxnFilter(),
    onFilterChange: (TxnFilter) -> Unit = {},
    onLoad: (sortBy: String, sortDir: String, category: String?, from: String?, to: String?, preset: Int) -> Unit,
    onToggleTransfer: (String, Boolean) -> Unit = { _, _ -> },
    onUpdateNotes: (String, String) -> Unit = { _, _ -> },
    onUpdateTransaction: suspend (String, UpdateTxnReq) -> String? = { _, _ -> "Could not save the transaction." },
    onUpdateCategory: ((String, String) -> Unit)? = null,
    lastExcludedDuplicateId: String? = null,
    onExcludeDuplicate: (String) -> Unit = {},
    onDeleteTransaction: (String) -> Unit = {},
    onRestoreDuplicate: () -> Unit = {},
    deviceSyncStatus: @Composable () -> Unit = {},
) {
    var sortBy by remember(filter) { mutableStateOf(filter.sortBy) }
    var sortDir by remember(filter) { mutableStateOf(filter.sortDir) }
    var showSortMenu by remember { mutableStateOf(false) }
    var showCatFilter by remember { mutableStateOf(false) }
    var showCustomDatePicker by remember { mutableStateOf(false) }
    var showFromPicker by remember { mutableStateOf(false) }
    var showToPicker by remember { mutableStateOf(false) }
    var searchQuery by remember(filter.search) { mutableStateOf(filter.search) }
    val filteredData = txnState
    val listState = rememberLazyListState()
    LaunchedEffect(searchQuery) {
        delay(300)
        if (searchQuery != filter.search) onFilterChange(filter.copy(search = searchQuery))
    }
    LaunchedEffect(filter) { listState.scrollToItem(0) }
    LaunchedEffect(listState, hasMore, isLoading, isLoadingMore, moreError, txnState?.page) {
        snapshotFlow { listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 }
            .distinctUntilChanged().collect { last ->
                if (last >= (txnState?.data?.size ?: 0) - 8 && hasMore && !isLoading && !isLoadingMore && moreError == null) onLoadMore()
            }
    }

    val fmt = DateTimeFormatter.ISO_LOCAL_DATE

    fun reload(presetOverride: Int? = null, fromOverride: String? = null, toOverride: String? = null, categoryOverride: String? = null) {
        val p = presetOverride ?: filter.preset
        val cat = categoryOverride ?: filter.category
        val f = fromOverride ?: filter.from
        val t = toOverride ?: filter.to
        val presetDef = presets[p]
        val (from, to) = if (p == presets.size - 1) {
            f?.ifBlank { null } to t?.ifBlank { null }
        } else {
            presetDef.from to presetDef.to
        }
        onLoad(sortBy, sortDir, cat, from, to, p)
    }

    // Initial load only when no data exists
    LaunchedEffect(filter) {
        reload()
    }

    // Date picker dialogs
    if (showFromPicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = (filter.from ?: "").ifBlank { null }
                ?.let { LocalDate.parse(it, fmt).toEpochDay() * 86400000 }
                ?: System.currentTimeMillis()
        )
        DatePickerDialog(
            onDismissRequest = { showFromPicker = false },
            confirmButton = {
                TextButton(onClick = {
                    datePickerState.selectedDateMillis?.let { millis ->
                        val newFrom = LocalDate.ofEpochDay(millis / 86400000).format(fmt); onFilterChange(filter.copy(from = newFrom)); reload(fromOverride = newFrom)
                    }
                    showFromPicker = false
                }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { showFromPicker = false }) { Text("Cancel") }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    if (showToPicker) {
        val datePickerState = rememberDatePickerState(
            initialSelectedDateMillis = (filter.to ?: "").ifBlank { null }
                ?.let { LocalDate.parse(it, fmt).toEpochDay() * 86400000 }
                ?: System.currentTimeMillis()
        )
        DatePickerDialog(
            onDismissRequest = { showToPicker = false },
            confirmButton = {
                TextButton(onClick = {
                    datePickerState.selectedDateMillis?.let { millis ->
                        val newTo = LocalDate.ofEpochDay(millis / 86400000).format(fmt); onFilterChange(filter.copy(to = newTo)); reload(toOverride = newTo)
                    }
                    showToPicker = false
                }) { Text("OK") }
            },
            dismissButton = {
                TextButton(onClick = { showToPicker = false }) { Text("Cancel") }
            }
        ) {
            DatePicker(state = datePickerState)
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(16.dp).imePadding()) {
        Text("Transactions", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        deviceSyncStatus()
        Spacer(Modifier.height(6.dp))

        // Local search
        OutlinedTextField(value = searchQuery, onValueChange = { searchQuery = it },
            placeholder = { Text("Search payee or category…", fontSize = 12.sp) },
            singleLine = true, modifier = Modifier.fillMaxWidth().height(52.dp),
            textStyle = LocalTextStyle.current.copy(fontSize = 13.sp),
            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(18.dp)) },
            trailingIcon = { if (searchQuery.isNotBlank()) IconButton(onClick = { searchQuery = "" }) { Icon(Icons.Default.Clear, contentDescription = null, modifier = Modifier.size(16.dp)) } }
        )
        Spacer(Modifier.height(6.dp))

        FilterChip(
            selected = filter.duplicatesOnly,
            onClick = { onFilterChange(filter.copy(duplicatesOnly = !filter.duplicatesOnly)) },
            label = { Text("Possible duplicates") }
        )
        if (filter.duplicatesOnly) {
            Text("Matching records or card confirmations linked to a CRED debit. Repeated payments may be legitimate. Exclude only confirmed duplicates.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (lastExcludedDuplicateId != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Transaction removed.", style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onRestoreDuplicate) { Text("Undo") }
            }
        }

        // Date presets row (horizontally scrollable)
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            presets.forEachIndexed { i, preset ->
                FilterChip(
                    selected = filter.preset == i,
                    onClick = {
                        val newPreset = i
                        val p = presets[i]
                        val newFrom = p.from ?: ""
                        val newTo = p.to ?: ""
                        onFilterChange(filter.copy(preset = newPreset, from = newFrom, to = newTo))
                        if (i == presets.size - 1) showCustomDatePicker = true
                        reload(presetOverride = newPreset, fromOverride = newFrom, toOverride = newTo)
                    },
                    label = { Text(preset.label, fontSize = 10.sp) },
                    modifier = Modifier.height(30.dp)
                )
            }
        }

        // Custom date inputs
        if (filter.preset == presets.size - 1) {
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = filter.from ?: "",
                    onValueChange = { onFilterChange(filter.copy(from = it)) },
                    label = { Text("From", fontSize = 11.sp) },
                    placeholder = { Text("YYYY-MM-DD", fontSize = 10.sp) },
                    modifier = Modifier.weight(1f).height(56.dp),
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    trailingIcon = {
                        IconButton(onClick = { showFromPicker = true }) {
                            Icon(Icons.Default.CalendarMonth, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                    }
                )
                Text("—", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(
                    value = filter.to ?: "",
                    onValueChange = { onFilterChange(filter.copy(to = it)) },
                    label = { Text("To", fontSize = 11.sp) },
                    placeholder = { Text("YYYY-MM-DD", fontSize = 10.sp) },
                    modifier = Modifier.weight(1f).height(56.dp),
                    singleLine = true,
                    textStyle = LocalTextStyle.current.copy(fontSize = 13.sp, lineHeight = 18.sp),
                    trailingIcon = {
                        IconButton(onClick = { showToPicker = true }) {
                            Icon(Icons.Default.CalendarMonth, contentDescription = null, modifier = Modifier.size(18.dp))
                        }
                    }
                )
            }
        }

        Spacer(Modifier.height(8.dp))

        // Sort + Category filter row
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box {
                FilledTonalButton(onClick = { showSortMenu = true }, modifier = Modifier.height(36.dp)) {
                    Icon(Icons.Default.Sort, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(
                        when (sortBy) {
                            "amount" -> if (sortDir == "desc") "Amount ↓" else "Amount ↑"
                            else -> if (sortDir == "desc") "Date ↓" else "Date ↑"
                        }, fontSize = 12.sp
                    )
                }
                DropdownMenu(expanded = showSortMenu, onDismissRequest = { showSortMenu = false }) {
                    DropdownMenuItem(text = { Text("Date: newest first") }, onClick = { sortBy = "date"; sortDir = "desc"; showSortMenu = false; reload() })
                    DropdownMenuItem(text = { Text("Date: oldest first") }, onClick = { sortBy = "date"; sortDir = "asc"; showSortMenu = false; reload() })
                    DropdownMenuItem(text = { Text("Amount: highest first") }, onClick = { sortBy = "amount"; sortDir = "desc"; showSortMenu = false; reload() })
                    DropdownMenuItem(text = { Text("Amount: lowest first") }, onClick = { sortBy = "amount"; sortDir = "asc"; showSortMenu = false; reload() })
                }
            }

            if (categories.isNotEmpty()) {
                Box {
                    FilledTonalButton(onClick = { showCatFilter = true }, modifier = Modifier.height(36.dp)) {
                        Icon(Icons.Default.FilterList, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(filter.category ?: "All", fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    DropdownMenu(expanded = showCatFilter, onDismissRequest = { showCatFilter = false }) {
                        DropdownMenuItem(text = { Text("All categories") }, onClick = { onFilterChange(filter.copy(category = null)); showCatFilter = false; reload(categoryOverride = null) })
                        categories.forEach { cat ->
                            DropdownMenuItem(text = { Text(cat) }, onClick = { onFilterChange(filter.copy(category = cat)); showCatFilter = false; reload(categoryOverride = cat) })
                        }
                    }
                }
            }
        }

        Spacer(Modifier.height(8.dp))

        if (error != null) {
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer), modifier = Modifier.fillMaxWidth()) {
                Text(error, modifier = Modifier.padding(12.dp), fontSize = 13.sp)
            }
            Spacer(Modifier.height(8.dp))
        }

        Box(modifier = Modifier.fillMaxSize()) {
            if (isLoading && txnState == null) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
                return@Column
            }

            val txns = filteredData?.data ?: emptyList()

            if (txns.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text("📄", fontSize = 36.sp)
                        Spacer(Modifier.height(8.dp))
                        Text("No transactions found", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text("Try changing the date range or upload a new statement", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.height(16.dp))
                        Button(onClick = { onFilterChange(filter.copy(preset = 0, from = null, to = null)); reload(presetOverride = 0, fromOverride = null, toOverride = null) }) { Text("Show all time") }
                    }
                }
                return@Column
            }

            // Content
            Column {
                Text("${filteredData?.total ?: 0} transactions", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(8.dp))

                LazyColumn(state = listState, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(txns, key = { it.id }) { txn -> SwipeToDeleteRow(onDelete = { onDeleteTransaction(txn.id) }) { TransactionCard(txn = txn, allCategories = categories, onToggleTransfer = onToggleTransfer, onUpdateNotes = onUpdateNotes, onUpdateTransaction = onUpdateTransaction, onUpdateCategory = onUpdateCategory, onExcludeDuplicate = onExcludeDuplicate, onDeleteTransaction = onDeleteTransaction) } }
                    item(key = "pagination") {
                        when {
                            isLoadingMore -> Box(Modifier.fillMaxWidth().padding(16.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(24.dp)) }
                            moreError != null -> TextButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) { Text(moreError) }
                            hasMore -> TextButton(onClick = onLoadMore, modifier = Modifier.fillMaxWidth()) { Text("Load more transactions") }
                            else -> Text("All ${txns.size} transactions loaded", Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }

                }
            }

            // Loading overlay on top
            if (isLoading && txnState != null) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(MaterialTheme.colorScheme.surface.copy(alpha = 0.7f)),
                    contentAlignment = Alignment.Center
                ) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(28.dp),
                        strokeWidth = 3.dp,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}

/** Swipe a transaction row left to delete it; the Undo banner restores it. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SwipeToDeleteRow(onDelete: () -> Unit, content: @Composable () -> Unit) {
    val state = rememberSwipeToDismissBoxState(confirmValueChange = { value ->
        if (value == SwipeToDismissBoxValue.EndToStart) onDelete()
        false // snap back; the row leaves the list once the server state refreshes
    })
    SwipeToDismissBox(
        state = state,
        enableDismissFromStartToEnd = false,
        backgroundContent = {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.error, RoundedCornerShape(12.dp)).padding(horizontal = 20.dp),
                contentAlignment = Alignment.CenterEnd
            ) { Text("Delete", color = MaterialTheme.colorScheme.onError, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold) }
        },
        content = { content() }
    )
}

@Composable
private fun TransactionCard(
    txn: TxnRow,
    allCategories: List<String> = emptyList(),
    onToggleTransfer: (String, Boolean) -> Unit,
    onUpdateNotes: (String, String) -> Unit,
    onUpdateTransaction: suspend (String, UpdateTxnReq) -> String?,
    onUpdateCategory: ((String, String) -> Unit)? = null,
    onExcludeDuplicate: (String) -> Unit = {},
    onDeleteTransaction: (String) -> Unit = {}
) {
    var showNotes by remember { mutableStateOf(false) }
    var notesText by remember { mutableStateOf(txn.notes) }
    var showCatMenu by remember { mutableStateOf(false) }
    var newCat by remember { mutableStateOf("") }
    var showOverflow by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(false) }
    var confirmDuplicate by remember { mutableStateOf(false) }
    var editingTransaction by rememberSaveable(txn.id) { mutableStateOf(false) }
    if (editingTransaction) {
        TransactionEditor(txn, onSave = onUpdateTransaction, onClose = { editingTransaction = false })
    }
    if (confirmDuplicate) {
        AlertDialog(
            onDismissRequest = { confirmDuplicate = false },
            title = { Text("Exclude duplicate?") },
            text = { Text("${txn.description} · ${formatINR(txn.amount)} · ${formatDate(txn.valueDate)}. Only confirm if this is the same payment as the matching record. You can undo this.") },
            confirmButton = { TextButton(onClick = { confirmDuplicate = false; onExcludeDuplicate(txn.id) }) { Text("Exclude duplicate") } },
            dismissButton = { TextButton(onClick = { confirmDuplicate = false }) { Text("Cancel") } }
        )
    }

    Card(
        modifier = Modifier.fillMaxWidth().clickable { expanded = !expanded },
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp).animateContentSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = if (txn.direction == "debit") MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.size(36.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            if (txn.direction == "debit") Icons.Default.ArrowDownward else Icons.Default.ArrowUpward,
                            contentDescription = null, modifier = Modifier.size(18.dp),
                            tint = if (txn.direction == "debit") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary
                        )
                    }
                }
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(txn.description, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurface)
                    if (txn.possibleDuplicate) {
                        Text("Possible duplicate", fontSize = 11.sp, color = MaterialTheme.colorScheme.tertiary)
                    }
                    if (txn.notes.isNotBlank()) {
                        Text(txn.notes, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(formatDate(txn.valueDate), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(8.dp))
                        if (txn.isTransfer) { Spacer(Modifier.width(4.dp)); Surface(shape = RoundedCornerShape(4.dp), color = MaterialTheme.colorScheme.tertiaryContainer) { Text("↔", fontSize = 10.sp, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)) } }
                        // Inline clickable category (instead of separate badge + dropdown)
                        Box {
                            Surface(
                                onClick = { showCatMenu = true },
                                shape = RoundedCornerShape(4.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant
                            ) {
                                Text(txn.category, fontSize = 10.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            DropdownMenu(expanded = showCatMenu, onDismissRequest = { showCatMenu = false }, modifier = Modifier.heightIn(max = 240.dp)) {
                                allCategories.forEach { cat ->
                                    DropdownMenuItem(text = { Text(cat, fontSize = 11.sp) }, onClick = { onUpdateCategory?.invoke(txn.id, cat); showCatMenu = false }, modifier = Modifier.height(36.dp))
                                }
                                HorizontalDivider()
                                OutlinedTextField(value = newCat, onValueChange = { newCat = it }, placeholder = { Text("New…", fontSize = 12.sp) }, singleLine = true, modifier = Modifier.padding(horizontal = 8.dp).height(40.dp))
                                if (newCat.isNotBlank()) {
                                    DropdownMenuItem(text = { Text("Create \"$newCat\"", fontSize = 12.sp) }, onClick = { onUpdateCategory?.invoke(txn.id, newCat); showCatMenu = false; newCat = "" })
                                }
                            }
                        }
                    }
                }
                Column(horizontalAlignment = Alignment.End) {
                    Text(formatINR(if (txn.direction == "debit") -txn.amount else txn.amount, sign = true), fontSize = 15.sp, fontWeight = FontWeight.Bold,
                        color = if (txn.direction == "debit") MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.secondary,
                        style = LocalTextStyle.current.copy(fontFeatureSettings = "tnum"))
                    Box {
                        IconButton(onClick = { showOverflow = true }, modifier = Modifier.size(48.dp)) { Icon(Icons.Default.MoreVert, contentDescription = "Transaction actions", modifier = Modifier.size(20.dp)) }
                        DropdownMenu(expanded = showOverflow, onDismissRequest = { showOverflow = false }) {
                            DropdownMenuItem(
                                text = { Text("Edit transaction") },
                                onClick = { showOverflow = false; run { editingTransaction = true } },
                                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null) }
                            )
                            if (txn.possibleDuplicate) {
                                DropdownMenuItem(
                                    text = { Text("Exclude duplicate…", fontSize = 12.sp) },
                                    onClick = { showOverflow = false; confirmDuplicate = true }
                                )
                            }
                            DropdownMenuItem(
                                text = { Text(if (txn.isTransfer) "Remove transfer" else "Mark transfer", fontSize = 12.sp) },
                                onClick = { onToggleTransfer(txn.id, !txn.isTransfer); showOverflow = false },
                                leadingIcon = { Icon(Icons.Default.Repeat, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            )
                            DropdownMenuItem(
                                text = { Text("Delete", fontSize = 12.sp, color = MaterialTheme.colorScheme.error) },
                                onClick = { showOverflow = false; onDeleteTransaction(txn.id) },
                                leadingIcon = { Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.error) }
                            )
                            DropdownMenuItem(
                                text = { Text("Notes", fontSize = 12.sp) },
                                onClick = { showOverflow = false; showNotes = !showNotes; if (showNotes) notesText = txn.notes },
                                leadingIcon = { Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(16.dp)) }
                            )
                        }
                    }
                }
            }

            // Notes expand
            AnimatedVisibility(
                visible = showNotes,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        value = notesText, onValueChange = { notesText = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Add notes…", fontSize = 12.sp) },
                        singleLine = true,
                        textStyle = LocalTextStyle.current.copy(fontSize = 13.sp)
                    )
                    IconButton(onClick = { onUpdateNotes(txn.id, notesText); showNotes = false }) { Icon(Icons.Default.Check, contentDescription = "Save") }
                }
            }

            // Expanded detail
            AnimatedVisibility(
                visible = expanded,
                enter = expandVertically(),
                exit = shrinkVertically()
            ) {
                Column {
                    Spacer(Modifier.height(8.dp))
                    HorizontalDivider(color = KhataColors.hairline)
                    Spacer(Modifier.height(8.dp))
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(txn.description, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = MaterialTheme.colorScheme.onSurface)
                        TextButton(onClick = { run { editingTransaction = true } }) { Text("Edit transaction") }
                        DetailRow("Amount", formatINR(if (txn.direction == "debit") -txn.amount else txn.amount, sign = true))
                        DetailRow("Direction", txn.direction)
                        DetailRow("Category", txn.category)
                        DetailRow("Transaction date", formatDate(txn.txnDate))
                        DetailRow("Value date", formatDate(txn.valueDate))
                        DetailRow("Bank", txn.bank)
                        txn.smsSource?.paymentMethod?.let { DetailRow("Payment method", it) }
                        txn.bankRef?.takeIf { it.isNotBlank() }?.let { DetailRow("Bank reference", it) }
                        txn.balance?.let { DetailRow("Balance", formatINR(it)) }

                        if (txn.isTransfer) DetailRow("Transfer", "Yes")
                        if (txn.notes.isNotBlank()) DetailRow("Notes", txn.notes)
                    }
                }
            }
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 11.sp, color = KhataColors.textMuted)
        Text(value, fontSize = 11.sp, color = KhataColors.text, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
