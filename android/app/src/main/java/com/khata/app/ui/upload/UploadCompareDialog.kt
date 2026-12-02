package com.khata.app.ui.upload

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color as AndroidColor
import android.graphics.pdf.PdfRenderer
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.khata.app.viewmodel.UploadReviewState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
fun UploadCompareDialog(
    review: UploadReviewState,
    onDismiss: () -> Unit,
    onToggleTransfer: (Int, String?, Boolean) -> Unit,
    onEditTxn: (Int, String?, String, String, Double, String) -> Unit,
    onDeleteTxn: (Int, String?) -> Unit,
) {
    val context = LocalContext.current
    var editingIndex by remember { mutableStateOf<Int?>(null) }
    var editDate by remember { mutableStateOf("") }
    var editDesc by remember { mutableStateOf("") }
    var editAmount by remember { mutableStateOf("") }
    var editDirection by remember { mutableStateOf("debit") }

    var pdfPages by remember(review.fileUri, review.isPdf) { mutableStateOf<List<Bitmap>>(emptyList()) }
    var pdfError by remember(review.fileUri, review.isPdf) { mutableStateOf<String?>(null) }
    var pdfZoom by remember(review.fileUri, review.isPdf) { mutableStateOf(1f) }
    var expandPdf by remember(review.fileUri, review.isPdf) { mutableStateOf(false) }

    LaunchedEffect(review.fileUri, review.isPdf) {
        if (!review.isPdf) return@LaunchedEffect
        val loaded = withContext(Dispatchers.IO) {
            runCatching {
                val bitmaps = mutableListOf<Bitmap>()
                context.contentResolver.openFileDescriptor(review.fileUri, "r")?.use { pfd ->
                    PdfRenderer(pfd).use { renderer ->
                        val maxPages = renderer.pageCount.coerceAtMost(20)
                        for (i in 0 until maxPages) {
                            renderer.openPage(i).use { page ->
                                val scale = (1200f / page.width.coerceAtLeast(1)).coerceIn(1.2f, 2.5f)
                                val w = (page.width * scale).toInt().coerceAtLeast(1)
                                val h = (page.height * scale).toInt().coerceAtLeast(1)
                                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                                Canvas(bmp).drawColor(AndroidColor.WHITE)
                                page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                bitmaps.add(bmp)
                            }
                        }
                    }
                }
                bitmaps
            }
        }
        loaded.onSuccess { pdfPages = it }.onFailure { pdfError = it.message ?: "Could not preview PDF" }
    }

    if (editingIndex != null) {
        val idx = editingIndex!!
        val target = review.response.transactions.getOrNull(idx)
        AlertDialog(
            onDismissRequest = { editingIndex = null },
            title = { Text("Edit Transaction") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = editDate, onValueChange = { editDate = it }, label = { Text("Date (YYYY-MM-DD)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = editDesc, onValueChange = { editDesc = it }, label = { Text("Description") }, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = editAmount, onValueChange = { editAmount = it }, label = { Text("Amount") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = editDirection == "debit", onClick = { editDirection = "debit" }, label = { Text("Debit") })
                        FilterChip(selected = editDirection == "credit", onClick = { editDirection = "credit" }, label = { Text("Credit") })
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val amt = editAmount.toDoubleOrNull()
                    if (amt != null && amt > 0 && editDesc.isNotBlank()) {
                        onEditTxn(idx, target?.id, editDate.trim(), editDesc.trim(), amt, editDirection)
                        editingIndex = null
                    }
                }) { Text("Save") }
            },
            dismissButton = { TextButton(onClick = { editingIndex = null }) { Text("Cancel") } },
        )
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(modifier = Modifier.fillMaxSize().padding(8.dp), shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(Modifier.weight(1f)) {
                        Text("Side-by-Side Comparison", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                        Text("${review.response.bankDetected} · ${review.response.transactions.size} fetched · ${review.fileName}", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Button(onClick = onDismiss, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)) {
                        Text("Confirm", fontSize = 12.sp)
                    }
                }
                HorizontalDivider()
                Row(Modifier.fillMaxSize()) {
                    if (!expandPdf) {
                        // Left pane: Fetched transactions
                        Column(Modifier.weight(1f).fillMaxHeight().padding(6.dp)) {
                            Text("Fetched (${review.response.transactions.size})", fontWeight = FontWeight.SemiBold, fontSize = 12.sp, color = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.height(6.dp))
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxSize()) {
                                itemsIndexed(review.response.transactions) { idx, t ->
                                    Column(
                                        Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)).padding(8.dp),
                                    ) {
                                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                            Text(t.txnDate, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            Text(
                                                "${if (t.direction == "credit") "+" else "-"}₹${"%.2f".format(t.amount)}",
                                                fontSize = 11.sp,
                                                fontWeight = FontWeight.Bold,
                                                color = if (t.direction == "credit") Color(0xFF16A34A) else Color(0xFFDC2626),
                                            )
                                        }
                                        Text(t.description, fontSize = 11.sp, maxLines = 2)
                                        Spacer(Modifier.height(4.dp))
                                        Text(
                                            if (t.isTransfer) "Repayment / Transfer" else if (t.direction == "debit") "Spend" else "Income",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Medium,
                                            color = if (t.isTransfer) Color(0xFFCA8A04) else MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.padding(top = 4.dp)) {
                                            TextButton(
                                                onClick = { onToggleTransfer(idx, t.id, !t.isTransfer) },
                                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                                modifier = Modifier.height(26.dp),
                                            ) { Text(if (t.isTransfer) "Spend" else "Repay", fontSize = 10.sp) }
                                            TextButton(
                                                onClick = {
                                                    editingIndex = idx
                                                    editDate = t.txnDate
                                                    editDesc = t.description
                                                    editAmount = t.amount.toString()
                                                    editDirection = t.direction
                                                },
                                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                                modifier = Modifier.height(26.dp),
                                            ) { Text("Edit", fontSize = 10.sp) }
                                            TextButton(
                                                onClick = { onDeleteTxn(idx, t.id) },
                                                contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                                modifier = Modifier.height(26.dp),
                                            ) { Text("Del", fontSize = 10.sp, color = MaterialTheme.colorScheme.error) }
                                        }
                                    }
                                }
                            }
                        }

                        VerticalDivider()
                    }

                    // Right pane: Original PDF pages or Excel/CSV source rows
                    Column(Modifier.weight(1f).fillMaxHeight().padding(6.dp)) {
                        Row(
                            Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                if (review.isPdf) "PDF Document" else "Source Rows (${review.response.sourceRows.size})",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.primary,
                            )
                            if (review.isPdf && pdfPages.isNotEmpty()) {
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                                    TextButton(
                                        onClick = { pdfZoom = (pdfZoom - 0.5f).coerceAtLeast(1f) },
                                        enabled = pdfZoom > 1f,
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        modifier = Modifier.height(26.dp).widthIn(min = 28.dp),
                                    ) { Text("−", fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                                    TextButton(
                                        onClick = { pdfZoom = 1f },
                                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                                        modifier = Modifier.height(26.dp).widthIn(min = 36.dp),
                                    ) { Text("${(pdfZoom * 100).toInt()}%", fontSize = 10.sp) }
                                    TextButton(
                                        onClick = { pdfZoom = (pdfZoom + 0.5f).coerceAtMost(4f) },
                                        enabled = pdfZoom < 4f,
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        modifier = Modifier.height(26.dp).widthIn(min = 28.dp),
                                    ) { Text("+", fontSize = 13.sp, fontWeight = FontWeight.Bold) }
                                    TextButton(
                                        onClick = { expandPdf = !expandPdf },
                                        contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                        modifier = Modifier.height(26.dp).widthIn(min = 40.dp),
                                    ) { Text(if (expandPdf) "Split" else "Full", fontSize = 10.sp) }
                                }
                            }
                        }
                        Spacer(Modifier.height(6.dp))
                        if (review.isPdf) {
                            when {
                                pdfError != null && review.response.sourceRows.isEmpty() -> Text(pdfError!!, fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                                pdfPages.isNotEmpty() -> BoxWithConstraints(Modifier.fillMaxSize().clipToBounds()) {
                                    val baseWidth = maxWidth
                                    val hScroll = rememberScrollState()
                                    Box(
                                        Modifier
                                            .fillMaxSize()
                                            .pointerInput(Unit) {
                                                detectTapGestures(
                                                    onDoubleTap = {
                                                        pdfZoom = if (pdfZoom > 1.2f) 1f else 2.5f
                                                    },
                                                )
                                            }
                                            .pointerInput(Unit) {
                                                awaitEachGesture {
                                                    awaitFirstDown(requireUnconsumed = false)
                                                    do {
                                                        val event = awaitPointerEvent()
                                                        val pressedCount = event.changes.count { it.pressed }
                                                        if (pressedCount >= 2) {
                                                            val zoomChange = event.calculateZoom()
                                                            if (zoomChange != 1f) {
                                                                pdfZoom = (pdfZoom * zoomChange).coerceIn(1f, 4f)
                                                                event.changes.forEach { it.consume() }
                                                            }
                                                        }
                                                    } while (event.changes.any { it.pressed })
                                                }
                                            }
                                            .horizontalScroll(hScroll),
                                    ) {
                                        LazyColumn(
                                            verticalArrangement = Arrangement.spacedBy(8.dp),
                                            modifier = Modifier.width(baseWidth * pdfZoom).fillMaxHeight(),
                                        ) {
                                            items(pdfPages) { bmp ->
                                                Image(
                                                    bitmap = bmp.asImageBitmap(),
                                                    contentDescription = "PDF page",
                                                    contentScale = ContentScale.FillWidth,
                                                    modifier = Modifier
                                                        .fillMaxWidth()
                                                        .background(Color.White)
                                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                                )
                                            }
                                        }
                                    }
                                }
                                else -> SourceRowsPane(review)
                            }
                        } else {
                            SourceRowsPane(review)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceRowsPane(review: UploadReviewState) {
    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxSize()) {
        items(review.response.sourceRows) { sr ->
            Column(
                Modifier.fillMaxWidth().border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(8.dp)).padding(8.dp),
            ) {
                Text(sr.txnDate, fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(sr.description, fontSize = 11.sp, maxLines = 2)
                Row(Modifier.fillMaxWidth().padding(top = 2.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(sr.debit?.let { "Dr ₹${"%.2f".format(it)}" } ?: "", fontSize = 10.sp, color = Color(0xFFDC2626))
                    Text(sr.credit?.let { "Cr ₹${"%.2f".format(it)}" } ?: "", fontSize = 10.sp, color = Color(0xFF16A34A))
                }
                sr.balance?.let { bal ->
                    Text("Bal ₹${"%.2f".format(bal)}", fontSize = 10.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
    }
}
