package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.data.local.*
import com.example.domain.CustomerLedgerEntry
import com.example.ui.components.BakirKhataTopBar
import com.example.ui.components.EmptyLedgerState
import com.example.ui.components.PdfPreviewAndActionsDialog
import com.example.util.CurrencyUtils
import com.example.util.PdfGenerator
import kotlinx.coroutines.launch
import java.io.File

private data class LedgerTableRow(
    val idKey: String,
    val entry: CustomerLedgerEntry,
    val shortDate: String,
    val description: String,
    val bakiText: String,
    val jomaText: String,
    val balanceText: String,
    val isCancelledOrReversed: Boolean,
    val isCarryover: Boolean
)

@Composable
fun CustomerLedgerScreen(
    customer: CustomerEntity?,
    entries: List<CustomerLedgerEntry>,
    halKhataPeriods: List<HalKhataPeriodEntity> = emptyList(),
    activePeriodId: Long? = null,
    selectedPeriodId: Long? = null,
    onSelectPeriod: (Long?) -> Unit = {},
    settings: AppSettingsEntity,
    pdfGenerator: PdfGenerator,
    onGenerateCustomerPdf: suspend (CustomerEntity) -> File,
    onBack: () -> Unit,
    onQuickPayment: (Long) -> Unit,
    onQuickCredit: (Long) -> Unit,
    onNewMemo: (Long) -> Unit,
    onReversePayment: (Long, String) -> Unit,
    onCorrectPayment: (Long, Long, String) -> Unit,
    onReverseCredit: (Long, String) -> Unit,
    onCorrectCredit: (Long, Long, String) -> Unit = { _, _, _ -> },
    onCancelMemo: (Long, String) -> Unit,
    onCorrectMemo: (Long, String, Long?, Long?) -> Unit = { _, _, _, _ -> },
    onMessage: (String) -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var previewPdfFile by remember { mutableStateOf<File?>(null) }
    var selectedMenuTarget by remember { mutableStateOf<LedgerTableRow?>(null) }
    var correctionDialogMode by remember { mutableStateOf<Pair<CustomerLedgerEntry, Boolean>?>(null) } // Boolean = isEditMode

    val effectivePeriodId = selectedPeriodId ?: activePeriodId
    val isViewingOldPeriod = activePeriodId != null && effectivePeriodId != null && effectivePeriodId != activePeriodId
    val oldPeriods = remember(halKhataPeriods, activePeriodId) {
        halKhataPeriods.filter { it.id != activePeriodId && it.status != HalKhataStatus.ACTIVE }
    }

    if (customer == null) {
        Scaffold(topBar = { BakirKhataTopBar(title = "কাস্টমার খাতা", onBack = onBack) }) { p ->
            Box(Modifier.fillMaxSize().padding(p), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        }
        return
    }

    val cur = settings.currencySymbol
    val debtAgeDays = customer.oldestUnpaidTimestamp?.let {
        if (customer.currentBalancePaisa > 0L) CurrencyUtils.daysBetween(it) else 0
    } ?: 0

    val displayBalance = remember(customer, entries, isViewingOldPeriod) {
        if (isViewingOldPeriod) entries.firstOrNull()?.runningBalancePaisa ?: 0L else customer.currentBalancePaisa
    }

    // Build chronological compact 5-column khata table rows (oldest top -> newest bottom)
    val tableRows = remember(entries) {
        val chronological = entries.asReversed()
        val result = mutableListOf<LedgerTableRow>()
        for (entry in chronological) {
            val shortDate = CurrencyUtils.formatShortDateBn(entry.timestamp)
            when (entry) {
                is CustomerLedgerEntry.MemoEntry -> {
                    val m = entry.memoWithItems.memo
                    val cancelledTag = if (m.isCancelled) " [বাতিল]" else ""
                    if (m.outstandingPaisa > 0L && m.paidPaisa > 0L) {
                        val balAfterBill = entry.runningBalancePaisa + if (m.isCancelled) 0L else m.paidPaisa
                        result.add(
                            LedgerTableRow(
                                idKey = "memo_bill_${m.id}_${entry.timestamp}",
                                entry = entry,
                                shortDate = shortDate,
                                description = "${m.notes.ifBlank { "মাল ক্রয়" }}$cancelledTag",
                                bakiText = "+${CurrencyUtils.formatCompactNumberBn(m.grandTotalPaisa)}",
                                jomaText = "",
                                balanceText = CurrencyUtils.formatCompactNumberBn(balAfterBill),
                                isCancelledOrReversed = m.isCancelled,
                                isCarryover = false
                            )
                        )
                        result.add(
                            LedgerTableRow(
                                idKey = "memo_paid_${m.id}_${entry.timestamp}",
                                entry = entry,
                                shortDate = shortDate,
                                description = "নগদ জমা (মেমো)$cancelledTag",
                                bakiText = "",
                                jomaText = "-${CurrencyUtils.formatCompactNumberBn(m.paidPaisa)}",
                                balanceText = CurrencyUtils.formatCompactNumberBn(entry.runningBalancePaisa),
                                isCancelledOrReversed = m.isCancelled,
                                isCarryover = false
                            )
                        )
                    } else if (m.outstandingPaisa > 0L) {
                        result.add(
                            LedgerTableRow(
                                idKey = "memo_${m.id}_${entry.timestamp}",
                                entry = entry,
                                shortDate = shortDate,
                                description = "${m.notes.ifBlank { "মাল ক্রয়" }}$cancelledTag",
                                bakiText = "+${CurrencyUtils.formatCompactNumberBn(m.outstandingPaisa)}",
                                jomaText = "",
                                balanceText = CurrencyUtils.formatCompactNumberBn(entry.runningBalancePaisa),
                                isCancelledOrReversed = m.isCancelled,
                                isCarryover = false
                            )
                        )
                    } else {
                        result.add(
                            LedgerTableRow(
                                idKey = "memo_${m.id}_${entry.timestamp}",
                                entry = entry,
                                shortDate = shortDate,
                                description = "${m.notes.ifBlank { "নগদ ক্রয়" }}$cancelledTag",
                                bakiText = "",
                                jomaText = "-${CurrencyUtils.formatCompactNumberBn(m.paidPaisa)}",
                                balanceText = CurrencyUtils.formatCompactNumberBn(entry.runningBalancePaisa),
                                isCancelledOrReversed = m.isCancelled,
                                isCarryover = false
                            )
                        )
                    }
                }
                is CustomerLedgerEntry.QuickCreditEntry -> {
                    val c = entry.credit
                    val cancelledTag = if (c.isReversed) " [বাতিল]" else ""
                    val desc = when {
                        c.sourceType == CreditSourceType.OPENING_CARRYOVER -> "পূর্বের বাকি$cancelledTag"
                        c.notes.isNotBlank() -> "${c.notes}$cancelledTag"
                        c.description.isNotBlank() -> "${c.description}$cancelledTag"
                        else -> "দ্রুত বাকি$cancelledTag"
                    }
                    result.add(
                        LedgerTableRow(
                            idKey = "crd_${c.id}_${entry.timestamp}",
                            entry = entry,
                            shortDate = shortDate,
                            description = desc,
                            bakiText = "+${CurrencyUtils.formatCompactNumberBn(c.amountPaisa)}",
                            jomaText = "",
                            balanceText = CurrencyUtils.formatCompactNumberBn(entry.runningBalancePaisa),
                            isCancelledOrReversed = c.isReversed,
                            isCarryover = c.sourceType != CreditSourceType.QUICK_CREDIT
                        )
                    )
                }
                is CustomerLedgerEntry.PaymentEntry -> {
                    val p = entry.payment
                    val cancelledTag = if (p.isReversed) " [বাতিল]" else ""
                    val base = when {
                        p.notes.isBlank() -> "নগদ জমা"
                        p.notes.trim() == "হালখাতা জমা" -> "হালখাতা জমা"
                        else -> p.notes
                    }
                    result.add(
                        LedgerTableRow(
                            idKey = "pay_${p.id}_${entry.timestamp}",
                            entry = entry,
                            shortDate = shortDate,
                            description = "$base$cancelledTag",
                            bakiText = "",
                            jomaText = "-${CurrencyUtils.formatCompactNumberBn(p.amountPaisa)}",
                            balanceText = CurrencyUtils.formatCompactNumberBn(entry.runningBalancePaisa),
                            isCancelledOrReversed = p.isReversed,
                            isCarryover = false
                        )
                    )
                }
            }
        }
        result.toList()
    }

    Scaffold(
        topBar = {
            BakirKhataTopBar(
                title = customer.name,
                subtitle = listOfNotNull(
                    customer.address.takeIf { it.isNotBlank() },
                    customer.mobile.takeIf { it.isNotBlank() }
                ).joinToString(" • ").ifEmpty { "কাস্টমার খাতা" },
                onBack = onBack,
                actions = {
                    IconButton(onClick = {
                        scope.launch {
                            try {
                                val pdf = onGenerateCustomerPdf(customer)
                                pdfGenerator.printPdfFile(context, pdf, "খাতা_${customer.name}")
                            } catch (e: Exception) {
                                onMessage("প্রিন্ট করা যায়নি: ${e.message ?: "ত্রুটি"}")
                            }
                        }
                    }) {
                        Icon(Icons.Default.Print, contentDescription = "প্রিন্ট লেজার")
                    }
                    IconButton(onClick = {
                        scope.launch {
                            try {
                                previewPdfFile = onGenerateCustomerPdf(customer)
                            } catch (e: Exception) {
                                onMessage("পিডিএফ তৈরি করা যায়নি: ${e.message ?: "ত্রুটি"}")
                            }
                        }
                    }) {
                        Icon(Icons.Default.PictureAsPdf, contentDescription = "পিডিএফ")
                    }
                    IconButton(onClick = {
                        scope.launch {
                            try {
                                val pdf = onGenerateCustomerPdf(customer)
                                pdfGenerator.shareFile(context, pdf, "application/pdf", "${customer.name} খাতা")
                            } catch (e: Exception) {
                                onMessage("শেয়ার করা যায়নি: ${e.message ?: "ত্রুটি"}")
                            }
                        }
                    }) {
                        Icon(Icons.Default.Share, contentDescription = "শেয়ার")
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // ১. উপরের সামারি কার্ড: শুধু বড় করে 'বর্তমান নিট বকেয়া'
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.4f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = if (isViewingOldPeriod) "পুরোনো খাতার সমাপনী বাকি" else "বর্তমান নিট বকেয়া",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = CurrencyUtils.formatBdt(displayBalance, cur),
                                style = MaterialTheme.typography.headlineLarge,
                                fontWeight = FontWeight.Bold,
                                color = if (displayBalance > 0L) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
                            )
                        }
                        if (!isViewingOldPeriod && debtAgeDays > 0) {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.secondaryContainer
                            ) {
                                Text(
                                    text = "${CurrencyUtils.toBengaliDigits(debtAgeDays.toString())} দিন",
                                    style = MaterialTheme.typography.labelMedium,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    fontWeight = FontWeight.Bold
                                )
                            }
                        }
                    }
                }
            }

            // ২. জমা, বাকি ও মেমো বাটন
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = { onQuickPayment(customer.id) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Payments, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("জমা")
                    }
                    OutlinedButton(
                        onClick = { onQuickCredit(customer.id) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.AddCard, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("বাকি")
                    }
                    OutlinedButton(
                        onClick = { onNewMemo(customer.id) },
                        modifier = Modifier.weight(1f).heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ReceiptLong, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("মেমো")
                    }
                }
            }

            if (oldPeriods.isNotEmpty()) {
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = !isViewingOldPeriod,
                            onClick = { onSelectPeriod(null) },
                            label = { Text("চলতি খাতা") }
                        )
                        oldPeriods.forEach { p ->
                            FilterChip(
                                selected = effectivePeriodId == p.id,
                                onClick = { onSelectPeriod(p.id) },
                                label = { Text(p.name) }
                            )
                        }
                    }
                }
            }

            if (tableRows.isEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        EmptyLedgerState(
                            title = if (isViewingOldPeriod) {
                                "এই পুরোনো খাতায় কোনো লেনদেন নেই"
                            } else if (customer.currentBalancePaisa == 0L && oldPeriods.isNotEmpty()) {
                                "নতুন খাতায় কোনো বাকি/লেনদেন নেই (৳ ০ থেকে শুরু)"
                            } else {
                                "এখনো কোনো লেনদেন নেই"
                            },
                            subtitle = if (isViewingOldPeriod) {
                                "নির্বাচিত হালখাতা কালে এই কাস্টমারের কোনো লেনদেন ছিল না।"
                            } else {
                                "উপরের বাটন থেকে জমা, বাকি বা মেমো যোগ করুন।"
                            }
                        )
                        if (!isViewingOldPeriod && oldPeriods.isNotEmpty()) {
                            OutlinedButton(
                                onClick = { onSelectPeriod(oldPeriods.first().id) },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text("পূর্ববর্তী খাতা (${oldPeriods.first().name}) দেখুন")
                            }
                        }
                    }
                }
            } else {
                // ৩ ও ৪. খাতার পাতার মতো চিকন সারির ৫-কলাম টেবিল
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (!isViewingOldPeriod) "লেনদেনের ওপর ট্যাপ করলে সংশোধন/বাতিল করা যাবে" else "সংরক্ষিত পুরোনো খাতা",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${CurrencyUtils.toBengaliDigits(tableRows.size.toString())} সারি",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                item {
                    LedgerTableHeaderRow()
                }

                itemsIndexed(tableRows, key = { _, row -> row.idKey }) { index, row ->
                    val rowBg = if (index % 2 == 0) {
                        MaterialTheme.colorScheme.surface
                    } else {
                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.28f)
                    }
                    val canModify = !isViewingOldPeriod && !row.isCancelledOrReversed && !row.isCarryover
                    LedgerCompactTableRow(
                        row = row,
                        backgroundColor = rowBg,
                        clickable = canModify,
                        onClick = {
                            if (canModify) {
                                selectedMenuTarget = row
                            } else if (row.isCarryover && !row.isCancelledOrReversed) {
                                onMessage("পূর্বের জের সরাসরি পরিবর্তন করা যায় না")
                            }
                        }
                    )
                }
            }
        }
    }

    previewPdfFile?.let { file ->
        PdfPreviewAndActionsDialog(
            file = file,
            title = "কাস্টমার লেজার: ${customer.name}",
            pdfGenerator = pdfGenerator,
            onMessage = onMessage,
            onDismiss = { previewPdfFile = null }
        )
    }

    // ৫. লেনদেনের লাইনে ট্যাপ করলে ছোট পপ-আপ মেনু
    selectedMenuTarget?.let { tapped ->
        val amountDisplay = when {
            tapped.bakiText.isNotBlank() -> "বাকি ${tapped.bakiText} $cur"
            tapped.jomaText.isNotBlank() -> "জমা ${tapped.jomaText} $cur"
            else -> ""
        }
        AlertDialog(
            onDismissRequest = { selectedMenuTarget = null },
            title = { Text("লেনদেন পরিচালনা") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = "${tapped.shortDate} • ${tapped.description}",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold
                            )
                            if (amountDisplay.isNotBlank()) {
                                Text(
                                    text = "$amountDisplay • জের: ${tapped.balanceText} $cur",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    Button(
                        onClick = {
                            correctionDialogMode = tapped.entry to true
                            selectedMenuTarget = null
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("টাকার অঙ্ক সংশোধন করুন")
                    }
                    OutlinedButton(
                        onClick = {
                            correctionDialogMode = tapped.entry to false
                            selectedMenuTarget = null
                        },
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.error),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.6f)),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                    ) {
                        Icon(Icons.Default.DeleteOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(8.dp))
                        Text("রিভার্স / বাতিল করুন")
                    }
                }
            },
            confirmButton = {},
            dismissButton = {
                TextButton(onClick = { selectedMenuTarget = null }) { Text("বন্ধ করুন") }
            }
        )
    }

    correctionDialogMode?.let { (entry, isEditMode) ->
        LedgerCorrectionDialog(
            entry = entry,
            isEditMode = isEditMode,
            currencySymbol = cur,
            onDismiss = { correctionDialogMode = null },
            onReversePayment = { id, reason ->
                onReversePayment(id, reason)
                correctionDialogMode = null
            },
            onCorrectPayment = { id, newPaisa, reason ->
                onCorrectPayment(id, newPaisa, reason)
                correctionDialogMode = null
            },
            onReverseCredit = { id, reason ->
                onReverseCredit(id, reason)
                correctionDialogMode = null
            },
            onCorrectCredit = { id, newPaisa, reason ->
                onCorrectCredit(id, newPaisa, reason)
                correctionDialogMode = null
            },
            onCancelMemo = { id, reason ->
                onCancelMemo(id, reason)
                correctionDialogMode = null
            },
            onCorrectMemo = { id, reason, newDiscount, newPaid ->
                onCorrectMemo(id, reason, newDiscount, newPaid)
                correctionDialogMode = null
            }
        )
    }
}

@Composable
private fun LedgerTableHeaderRow() {
    val borderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f))
            .border(1.dp, borderColor)
            .padding(horizontal = 6.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "তারিখ",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.width(56.dp),
            maxLines = 1
        )
        Text(
            text = "বিবরণ",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            maxLines = 1
        )
        Text(
            text = "বাকি +",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.error,
            textAlign = TextAlign.End,
            modifier = Modifier.width(62.dp),
            maxLines = 1
        )
        Text(
            text = "জমা -",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.primary,
            textAlign = TextAlign.End,
            modifier = Modifier.width(62.dp),
            maxLines = 1
        )
        Text(
            text = "জের",
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.End,
            modifier = Modifier.width(64.dp),
            maxLines = 1
        )
    }
}

@Composable
private fun LedgerCompactTableRow(
    row: LedgerTableRow,
    backgroundColor: androidx.compose.ui.graphics.Color,
    clickable: Boolean,
    onClick: () -> Unit
) {
    val borderColor = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
    val strike = if (row.isCancelledOrReversed) TextDecoration.LineThrough else TextDecoration.None
    val alphaFactor = if (row.isCancelledOrReversed) 0.52f else 1f

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(backgroundColor)
            .let { mod ->
                if (clickable) mod.clickable(onClick = onClick) else mod
            }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .defaultMinSize(minHeight = 36.dp)
                .padding(horizontal = 6.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = row.shortDate,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = alphaFactor),
                maxLines = 1,
                modifier = Modifier.width(56.dp)
            )
            Text(
                text = row.description,
                fontSize = 11.5.sp,
                lineHeight = 14.sp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alphaFactor),
                textDecoration = strike,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
            )
            Text(
                text = row.bakiText,
                fontSize = 11.5.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.error.copy(alpha = alphaFactor),
                textDecoration = strike,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.width(62.dp)
            )
            Text(
                text = row.jomaText,
                fontSize = 11.5.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary.copy(alpha = alphaFactor),
                textDecoration = strike,
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.width(62.dp)
            )
            Text(
                text = row.balanceText,
                fontSize = 11.5.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = alphaFactor),
                textAlign = TextAlign.End,
                maxLines = 1,
                modifier = Modifier.width(64.dp)
            )
        }
        HorizontalDivider(thickness = 0.8.dp, color = borderColor)
    }
}

@Composable
private fun LedgerCorrectionDialog(
    entry: CustomerLedgerEntry,
    isEditMode: Boolean,
    currencySymbol: String,
    onDismiss: () -> Unit,
    onReversePayment: (Long, String) -> Unit,
    onCorrectPayment: (Long, Long, String) -> Unit,
    onReverseCredit: (Long, String) -> Unit,
    onCorrectCredit: (Long, Long, String) -> Unit,
    onCancelMemo: (Long, String) -> Unit,
    onCorrectMemo: (Long, String, Long?, Long?) -> Unit
) {
    val initialAmountStr = remember(entry, isEditMode) {
        if (!isEditMode) ""
        else when (entry) {
            is CustomerLedgerEntry.PaymentEntry -> CurrencyUtils.formatPaisaToPlainInput(entry.payment.amountPaisa)
            is CustomerLedgerEntry.QuickCreditEntry -> CurrencyUtils.formatPaisaToPlainInput(entry.credit.amountPaisa)
            is CustomerLedgerEntry.MemoEntry -> CurrencyUtils.formatPaisaToPlainInput(entry.memoWithItems.memo.paidPaisa)
        }
    }
    var reason by remember { mutableStateOf("") }
    var newAmountText by remember { mutableStateOf(initialAmountStr) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    val titleText = if (isEditMode) "লেনদেন সংশোধন" else "লেনদেন রিভার্স / বাতিল"

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(titleText) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "মূল রেকর্ড অডিট লগে সংরক্ষিত রেখে হিসাব স্বয়ংক্রিয়ভাবে হালনাগাদ করা হবে।",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (isEditMode) {
                    val fieldLabel = when (entry) {
                        is CustomerLedgerEntry.PaymentEntry -> "সঠিক জমার পরিমাণ ($currencySymbol) *"
                        is CustomerLedgerEntry.QuickCreditEntry -> "সঠিক বাকির পরিমাণ ($currencySymbol) *"
                        is CustomerLedgerEntry.MemoEntry -> "নগদ জমার পরিমাণ ($currencySymbol) *"
                    }
                    OutlinedTextField(
                        value = newAmountText,
                        onValueChange = { newAmountText = it; errorMsg = null },
                        label = { Text(fieldLabel) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                OutlinedTextField(
                    value = reason,
                    onValueChange = { reason = it; errorMsg = null },
                    label = { Text("কারণ লিখুন *") },
                    placeholder = { Text(if (isEditMode) "যেমন: ভুল অঙ্ক লেখা হয়েছিল" else "যেমন: ভুল এন্ট্রি বাতিল") },
                    maxLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                if (errorMsg != null) {
                    Text(errorMsg!!, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanReason = reason.trim()
                    if (cleanReason.isEmpty()) {
                        errorMsg = "কারণ লিখুন"
                        return@Button
                    }
                    when (entry) {
                        is CustomerLedgerEntry.PaymentEntry -> {
                            if (isEditMode) {
                                val paisa = CurrencyUtils.parseBdtToPaisa(newAmountText)
                                if (paisa == null || paisa <= 0L) {
                                    errorMsg = "সঠিক টাকার পরিমাণ লিখুন"
                                    return@Button
                                }
                                onCorrectPayment(entry.payment.id, paisa, cleanReason)
                            } else {
                                onReversePayment(entry.payment.id, cleanReason)
                            }
                        }
                        is CustomerLedgerEntry.QuickCreditEntry -> {
                            if (isEditMode) {
                                val paisa = CurrencyUtils.parseBdtToPaisa(newAmountText)
                                if (paisa == null || paisa <= 0L) {
                                    errorMsg = "সঠিক টাকার পরিমাণ লিখুন"
                                    return@Button
                                }
                                onCorrectCredit(entry.credit.id, paisa, cleanReason)
                            } else {
                                onReverseCredit(entry.credit.id, cleanReason)
                            }
                        }
                        is CustomerLedgerEntry.MemoEntry -> {
                            if (isEditMode) {
                                val paisa = CurrencyUtils.parseBdtToPaisa(newAmountText)
                                if (paisa == null || paisa < 0L) {
                                    errorMsg = "সঠিক টাকার পরিমাণ লিখুন"
                                    return@Button
                                }
                                onCorrectMemo(entry.memoWithItems.memo.id, cleanReason, null, paisa)
                            } else {
                                onCancelMemo(entry.memoWithItems.memo.id, cleanReason)
                            }
                        }
                    }
                },
                colors = if (!isEditMode) ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                else ButtonDefaults.buttonColors()
            ) {
                Text(if (isEditMode) "সংশোধন নিশ্চিত করুন" else "বাতিল নিশ্চিত করুন")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("বন্ধ করুন") }
        }
    )
}
