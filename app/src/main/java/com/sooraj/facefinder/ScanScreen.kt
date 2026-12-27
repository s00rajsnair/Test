package com.sooraj.facefinder

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Tab 2, the progress: library status, the running scan, and what keeps it alive in the background. */
@Composable
fun ScanScreen(vm: MainViewModel, pad: PaddingValues) {
    val ctx = LocalContext.current
    val p by vm.progress.collectAsState()
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var confirmRebuild by remember { mutableStateOf(false) }
    LaunchedEffect(p.running) {
        while (p.running) {
            now = System.currentTimeMillis()
            delay(1000)
        }
    }

    Column(
        Modifier
            .padding(pad)
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Scan your photos", style = MaterialTheme.typography.headlineSmall)

        // Library summary
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                SectionTitle("Library")
                Stat("Gallery photos", if (vm.galleryCount > 0) "${vm.galleryCount}" else "...")
                Stat("Photos indexed", "${vm.indexed}")
                Stat("Of which in hidden folders", "${vm.hiddenIndexed}")
                Stat("Faces found", "${vm.facesIndexed}")
                if (!p.running && vm.indexed > 0 && vm.newPhotos > 0) {
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "${vm.newPhotos} new gallery photos are not scanned yet.",
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
        }

        // Progress / controls
        Card(
            Modifier.fillMaxWidth(),
            colors = if (p.running) CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            else CardDefaults.cardColors(),
        ) {
            Column(Modifier.padding(16.dp)) {
                when (p.phase) {
                    Phase.LISTING -> {
                        SectionTitle("Preparing")
                        LinearProgressIndicator(Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                        Text(p.message)
                        if (p.current.isNotEmpty()) Hint(p.current)
                    }
                    Phase.SCANNING -> {
                        SectionTitle("Scanning: ${p.percent}%")
                        LinearProgressIndicator(
                            progress = { if (p.total > 0) p.done.toFloat() / p.total else 0f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Spacer(Modifier.height(6.dp))
                        Text("${p.done} of ${p.total} photos")
                        Text("${formatSpeed(p.speed(now))}, ${formatEta(p.etaSeconds(now))}")
                        Text("${p.faces} faces found" + if (p.failed > 0) ", ${p.failed} unreadable files skipped" else "")
                        if (p.current.isNotEmpty()) Hint(p.current)
                    }
                    Phase.FINISHED -> {
                        SectionTitle("Scan complete")
                        Text("${p.total} photos checked, ${p.faces} faces indexed.")
                    }
                    Phase.STOPPED -> {
                        SectionTitle("Scan stopped")
                        Text("Progress is saved. Scanning again continues where it stopped.")
                    }
                    Phase.ERROR -> {
                        SectionTitle("Scan hit an error")
                        Text(p.message)
                    }
                    Phase.IDLE -> {
                        SectionTitle(if (vm.indexed == 0) "Not scanned yet" else "Ready")
                        Text(
                            if (vm.indexed == 0) "The first scan reads every photo once. After that, only new photos are scanned."
                            else "Scan again to pick up new photos."
                        )
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (p.running) {
                    OutlinedButton(onClick = { vm.stopScan() }, modifier = Modifier.fillMaxWidth()) { Text("Stop scan") }
                    Spacer(Modifier.height(6.dp))
                    Hint("Runs in the background with a notification. You can close the app or swipe it away.")
                } else {
                    Button(onClick = { vm.startScan() }, modifier = Modifier.fillMaxWidth()) {
                        Text(if (vm.indexed == 0) "Start scan" else "Scan new photos")
                    }
                    TextButton(
                        onClick = { confirmRebuild = true },
                        enabled = vm.indexed > 0,
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Rebuild index from scratch") }
                }
            }
        }

        // Options
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                SectionTitle("Options")
                SwitchRow(
                    "Include hidden folders",
                    "Folders with .nomedia or a dot in front. Needs All files access. Results are marked HIDDEN.",
                    vm.includeHidden,
                    enabled = !p.running,
                ) { vm.updateIncludeHidden(it) }
                if (vm.includeHidden && !vm.perms.allFiles) {
                    TextButton(onClick = { openAllFilesAccess(ctx) }) { Text("Allow All files access") }
                }
                SwitchRow(
                    "Thorough detection",
                    "Finds small, distant and side-on faces. Slower. Applies to photos scanned from now on.",
                    vm.thorough,
                    enabled = !p.running,
                ) { vm.updateThorough(it) }
            }
        }

        // Background health
        Card(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                SectionTitle("Keep scans running in the background")
                Health("Notifications", vm.perms.notifications) { openAppDetails(ctx) }
                Health("No battery restrictions", vm.perms.battery) { openBatteryExemption(ctx) }
                Health("All files access (hidden folders)", vm.perms.allFiles) { openAllFilesAccess(ctx) }
                Health(if (isVivoFamily) "iQOO autostart and background power" else "Phone's own background settings", vm.backgroundVisited, fixLabel = "Open") {
                    openOemBackgroundSettings(ctx)
                    vm.markBackgroundVisited()
                }
                Spacer(Modifier.height(6.dp))
                Hint(
                    "On iQOO also lock the app in Recents: open Recents, then swipe down on Face Finder (or tap its menu " +
                        "and choose Lock) so \"Clear all\" does not kill it."
                )
            }
        }
    }

    if (confirmRebuild) {
        AlertDialog(
            onDismissRequest = { confirmRebuild = false },
            title = { Text("Rebuild the index?") },
            text = { Text("Deletes the saved faces and scans every photo again. Use this after changing Thorough detection.") },
            confirmButton = {
                TextButton(onClick = { confirmRebuild = false; vm.rebuildIndex() }) { Text("Rebuild") }
            },
            dismissButton = { TextButton(onClick = { confirmRebuild = false }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Stat(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
        Text(label, modifier = Modifier.weight(1f))
        Text(value, style = MaterialTheme.typography.titleSmall)
    }
}

@Composable
private fun SwitchRow(title: String, hint: String, checked: Boolean, enabled: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Hint(hint)
        }
        Spacer(Modifier.width(8.dp))
        Switch(checked = checked, onCheckedChange = onChange, enabled = enabled)
    }
}

@Composable
private fun Health(label: String, ok: Boolean, fixLabel: String = "Fix", onFix: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(
            if (ok) Icons.Filled.CheckCircle else Icons.Filled.Warning,
            contentDescription = null,
            tint = if (ok) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error,
        )
        Spacer(Modifier.width(10.dp))
        Text(label, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
        TextButton(onClick = onFix) { Text(if (ok) "Open" else fixLabel) }
    }
}
