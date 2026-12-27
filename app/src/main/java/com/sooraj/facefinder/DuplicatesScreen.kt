package com.sooraj.facefinder

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Duplicates tab: exact copies and similar photos across the whole library, grouped, with bulk delete. */
@Composable
fun DuplicatesScreen(vm: MainViewModel, pad: PaddingValues) {
    val p by vm.progress.collectAsState()
    var preview by remember { mutableStateOf<Pair<DupGroup, DupItem>?>(null) }
    var confirmDeleteOne by remember { mutableStateOf<DupItem?>(null) }
    var dist by remember { mutableFloatStateOf(vm.similarDist.toFloat()) }
    BackHandler(enabled = vm.dupSelected.isNotEmpty()) { vm.clearDupSelection() }

    val groups = vm.dupGroups
    val extras = groups.sumOf { it.items.size - 1 }
    val reclaim = groups.sumOf { it.reclaimBytes }

    LazyColumn(
        Modifier.padding(pad).fillMaxSize(),
        contentPadding = PaddingValues(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text("Duplicates", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = vm.dupMode == 0, onClick = { vm.setDuplicateMode(0) }, label = { Text("Exact copies") })
                FilterChip(selected = vm.dupMode == 1, onClick = { vm.setDuplicateMode(1) }, label = { Text("Similar photos") })
            }
            Spacer(Modifier.height(4.dp))
            Hint(
                if (vm.dupMode == 0) "Byte-for-byte identical files, wherever they are on the phone."
                else "The same picture resized, recompressed or forwarded (WhatsApp copies), plus near-identical shots."
            )
        }

        item {
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp)) {
                    if (vm.dupMode == 1) {
                        val label = when {
                            dist <= 3 -> "Same photo only"
                            dist <= 7 -> "Same photo, edited or resized"
                            dist <= 11 -> "Near-identical shots too"
                            else -> "Loosely similar (check before deleting)"
                        }
                        Text("How close: $label", style = MaterialTheme.typography.titleSmall)
                        Slider(
                            value = dist,
                            onValueChange = { dist = it },
                            onValueChangeFinished = { vm.setSimilarity(dist.roundToInt()) },
                            valueRange = 1f..16f,
                            steps = 14,
                        )
                    }
                    if (vm.missingFingerprints > 0) {
                        Hint("${vm.missingFingerprints} photos still need a quick fingerprint. Run a scan in the Scan tab first for complete results.")
                        Spacer(Modifier.height(6.dp))
                    }
                    if (p.running) {
                        Hint("A scan is running. Results will be more complete after it finishes.")
                        Spacer(Modifier.height(6.dp))
                    }
                    if (vm.dupRunning) {
                        Text(if (vm.dupMode == 0 && vm.dupProgressTotal > 0) "Comparing files: ${vm.dupProgressDone} of ${vm.dupProgressTotal}" else "Looking for duplicates")
                        Spacer(Modifier.height(6.dp))
                        if (vm.dupMode == 0 && vm.dupProgressTotal > 0) {
                            LinearProgressIndicator(
                                progress = { vm.dupProgressDone.toFloat() / vm.dupProgressTotal },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else {
                            LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    } else {
                        Button(onClick = { vm.findDuplicates() }, modifier = Modifier.fillMaxWidth(), enabled = vm.indexed > 0) {
                            Text(if (vm.dupSearched) "Search again" else "Find duplicates")
                        }
                        if (vm.indexed == 0) Hint("Scan your photos first (Scan tab).")
                    }
                }
            }
        }

        if (vm.dupSearched && !vm.dupRunning) {
            item {
                if (groups.isEmpty()) {
                    Text("No duplicates found.", style = MaterialTheme.typography.titleMedium)
                } else {
                    Column {
                        Text("${groups.size} groups, $extras extra copies, ${formatBytes(reclaim)} to free", style = MaterialTheme.typography.titleMedium)
                        Hint("Green KEEP marks the best copy (biggest file, gallery over hidden folders). Tap photos to select or unselect, long press to view.")
                        Spacer(Modifier.height(6.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = { vm.selectAllExtras() }) { Text("Select all extras") }
                            if (vm.dupSelected.isNotEmpty()) TextButton(onClick = { vm.clearDupSelection() }) { Text("Clear") }
                        }
                    }
                }
            }
            items(groups, key = { it.id }) { g ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                "${g.items.size} copies, ${formatBytes(g.reclaimBytes)} extra",
                                style = MaterialTheme.typography.titleSmall,
                                modifier = Modifier.weight(1f),
                            )
                            TextButton(onClick = { vm.keepOnly(g, g.keep.key) }) { Text("Keep best only") }
                        }
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            items(g.items, key = { it.key }) { item ->
                                Column(Modifier.width(112.dp)) {
                                    PhotoTile(
                                        key = item.key,
                                        selected = item.key in vm.dupSelected,
                                        bottomLabel = formatBytes(item.size),
                                        hidden = item.hidden,
                                        topEndLabel = if (item.key == g.keep.key) "KEEP" else null,
                                        onClick = { vm.toggleDup(item.key) },
                                        onLongClick = { preview = g to item },
                                    )
                                    Text(
                                        shortPath(item.path).substringBeforeLast('/').substringAfterLast('/').ifEmpty { "Internal storage" },
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    preview?.let { (g, item) ->
        PhotoPreview(
            key = item.key,
            title = formatBytes(item.size) + (if (item.hidden) "   HIDDEN FOLDER" else "") + if (item.key == g.keep.key) "   suggested keep" else "",
            path = item.path,
            onDismiss = { preview = null },
        ) {
            TextButton(onClick = { vm.keepOnly(g, item.key); preview = null }) { Text("Keep only this") }
            TextButton(onClick = { vm.toggleDup(item.key); preview = null }) {
                Text(if (item.key in vm.dupSelected) "Unselect" else "Select")
            }
            TextButton(
                onClick = { confirmDeleteOne = item; preview = null },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Delete") }
        }
    }
    confirmDeleteOne?.let { item ->
        DeleteConfirmDialog(1, if (item.hidden) 1 else 0, vm.perms.allFiles, onConfirm = {
            confirmDeleteOne = null
            vm.delete(listOf(item.key))
        }, onDismiss = { confirmDeleteOne = null })
    }
}
