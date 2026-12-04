package com.CannedF0xy.hideout.ui.components

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BugReport
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.CannedF0xy.hideout.i18n.LocalStrings
import com.CannedF0xy.hideout.util.BugReport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun BugReportDialog(
    crash: String?,
    onDismiss: () -> Unit,
    onSent: () -> Unit,
    onDiscard: (() -> Unit)? = null
) {
    val context = LocalContext.current
    val strings = LocalStrings.current
    val scope = rememberCoroutineScope()
    var description by remember { mutableStateOf("") }
    var log by remember { mutableStateOf<String?>(null) }
    var showPreview by remember { mutableStateOf(false) }
    var sending by remember { mutableStateOf(false) }
    val discordInstalled = remember { BugReport.isDiscordInstalled(context) }

    LaunchedEffect(Unit) {
        log = withContext(Dispatchers.IO) { BugReport.collectLog() }
    }

    val compact = remember(description, log, crash) {
        log?.let { BugReport.compactReport(context, description, crash, it) }
    }

    fun copyAndOpen() {
        val text = compact ?: return
        BugReport.copyToClipboard(context, text)
        Toast.makeText(context, strings.bugReportCopied, Toast.LENGTH_LONG).show()
        BugReport.openDiscordServer(context)
        onSent()
    }

    fun shareFile() {
        val currentLog = log ?: return
        sending = true
        scope.launch {
            val fullReport = withContext(Dispatchers.IO) { BugReport.buildReport(context, description, crash, currentLog) }
            val summary = BugReport.compactReport(context, description, crash, currentLog)
            val started = BugReport.share(context, fullReport, summary, toDiscord = discordInstalled, chooserTitle = strings.bugReportChooserTitle)
            sending = false
            if (!started) Toast.makeText(context, strings.bugReportShareFailed, Toast.LENGTH_SHORT).show()
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth(0.92f)
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(Icons.Default.BugReport, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (crash != null) strings.crashReportTitle else strings.bugReportTitle,
                        color = MaterialTheme.colorScheme.onSurface,
                        fontWeight = FontWeight.Bold,
                        fontSize = 18.sp
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    if (crash != null) strings.crashReportIntro else strings.bugReportIntro,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 14.sp
                )
                Spacer(Modifier.height(14.dp))
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it.take(1000) },
                    modifier = Modifier.fillMaxWidth().heightIn(min = 96.dp),
                    placeholder = { Text(strings.bugReportDescriptionHint, fontSize = 14.sp) },
                    maxLines = 6
                )
                Spacer(Modifier.height(10.dp))
                Text(strings.bugReportPrivacy, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                Spacer(Modifier.height(4.dp))
                TextButton(onClick = { showPreview = !showPreview }, enabled = compact != null) {
                    Text(if (showPreview) strings.bugReportHidePreview else strings.bugReportPreview, color = MaterialTheme.colorScheme.primary)
                }
                if (showPreview && compact != null) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 260.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.onSurface.copy(alpha = 0.06f))
                            .verticalScroll(rememberScrollState())
                            .horizontalScroll(rememberScrollState())
                            .padding(10.dp)
                    ) {
                        Text(compact, color = MaterialTheme.colorScheme.onSurface, fontSize = 11.sp, fontFamily = FontFamily.Monospace)
                    }
                    Spacer(Modifier.height(8.dp))
                }
                Spacer(Modifier.height(4.dp))
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
                        .padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(strings.bugReportStepsTitle, color = MaterialTheme.colorScheme.onSurface, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    listOf(strings.bugReportStep1, strings.bugReportStep2, strings.bugReportStep3).forEachIndexed { index, step ->
                        Row {
                            Text("${index + 1}.", color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold, fontSize = 13.sp, modifier = Modifier.width(20.dp))
                            Text(step, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Button(
                    onClick = { copyAndOpen() },
                    enabled = compact != null && !sending,
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary)
                ) {
                    if (compact == null) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                    } else {
                        Text(strings.bugReportCopyAndOpen, color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { shareFile() }, enabled = compact != null && !sending) {
                        Text(strings.bugReportShareFile, color = MaterialTheme.colorScheme.primary)
                    }
                    Row {
                        if (onDiscard != null) {
                            TextButton(onClick = onDiscard) {
                                Text(strings.bugReportDiscard, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                        TextButton(onClick = onDismiss) {
                            Text(if (crash != null) strings.bugReportLater else strings.bugReportCancel, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun CrashReportPrompt() {
    val context = LocalContext.current
    var crash by remember { mutableStateOf<String?>(null) }
    var dismissed by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        crash = withContext(Dispatchers.IO) {
            if (BugReport.hasPendingCrash(context)) BugReport.pendingCrash(context) else null
        }
    }

    val pending = crash
    if (pending != null && !dismissed) {
        BugReportDialog(
            crash = pending,
            onDismiss = { dismissed = true },
            onSent = {
                BugReport.clearPendingCrash(context)
                dismissed = true
            },
            onDiscard = {
                BugReport.clearPendingCrash(context)
                dismissed = true
            }
        )
    }
}
