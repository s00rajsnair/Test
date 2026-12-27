package com.sooraj.facefinder

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private fun pct(x: Float) = "${(x * 100).roundToInt()}%"

/** Tab 3, the output: every photo that matches, with bulk delete, copy, share and export. */
@Composable
fun ResultsScreen(vm: MainViewModel, pad: PaddingValues) {
    val p by vm.progress.collectAsState()
    val shown by remember { derivedStateOf { vm.visibleMatches() } }
    var preview by remember { mutableStateOf<Match?>(null) }
    val selecting = vm.selected.isNotEmpty()

    Column(Modifier.padding(pad).fillMaxSize()) {
        if (vm.refs.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
                Text("No person selected", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(8.dp))
                Text("Add photos of the person first. Results show up here.")
                Spacer(Modifier.height(16.dp))
                Button(onClick = { vm.tab = 0 }) { Text("Go to Person") }
            }
        } else {

        // Header: who, how many, how strict
        Card(Modifier.fillMaxWidth().padding(12.dp)) {
            Column(Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.weight(1f, fill = false)) {
                        items(vm.refs.take(6)) { r ->
                            AsyncImage(
                                model = r.file, contentDescription = null, contentScale = ContentScale.Crop,
                                modifier = Modifier.size(36.dp).clip(CircleShape),
                            )
                        }
                    }
                    Spacer(Modifier.width(12.dp))
                    Text("${shown.size} photos", style = MaterialTheme.typography.titleLarge)
                }
                if (p.running) {
                    Spacer(Modifier.height(4.dp))
                    Hint("Scan ${p.percent}% done. Results update live as more photos are scanned.")
                } else if (vm.indexed == 0) {
                    Spacer(Modifier.height(4.dp))
                    Hint("Nothing scanned yet. Start a scan in the Scan tab.")
                }
                Spacer(Modifier.height(8.dp))
                Text("Match strictness: ${pct(vm.threshold)}", style = MaterialTheme.typography.titleSmall)
                Slider(value = vm.threshold, onValueChange = { vm.updateThreshold(it) }, valueRange = 0.35f..0.85f)
                Hint("Lower finds more photos but more wrong people. Raise it if you see strangers. Changes apply instantly.")
            }
        }

        // Filters
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val visibleAll = vm.matches.filter { it.score >= vm.threshold }
            FilterChip(selected = vm.filter == 0, onClick = { vm.filter = 0 }, label = { Text("All ${visibleAll.size}") })
            FilterChip(selected = vm.filter == 1, onClick = { vm.filter = 1 }, label = { Text("Gallery ${visibleAll.count { !it.hidden }}") })
            FilterChip(selected = vm.filter == 2, onClick = { vm.filter = 2 }, label = { Text("Hidden ${visibleAll.count { it.hidden }}") })
        }

        if (shown.isEmpty()) {
            Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
                Hint(if (p.running) "Matches appear here as the scan finds them." else "No matches at this strictness. Try lowering it or adding more reference photos.")
            }
        } else {
            Row(Modifier.fillMaxWidth().padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
                Hint(if (selecting) "${vm.selected.size} selected" else "Tap to view, long press to select.")
                Spacer(Modifier.weight(1f))
                if (selecting) TextButton(onClick = { vm.clearSelection() }) { Text("Clear") }
                TextButton(onClick = { vm.selectAll(shown.map { it.key }) }) { Text("Select all") }
            }
            LazyVerticalGrid(
                columns = GridCells.Fixed(3),
                modifier = Modifier.fillMaxSize().padding(horizontal = 8.dp),
            ) {
                items(shown, key = { it.key }) { m ->
                    Thumb(
                        m = m,
                        selected = m.key in vm.selected,
                        onClick = { if (selecting) vm.toggle(m.key) else preview = m },
                        onLongClick = { vm.toggle(m.key) },
                    )
                }
            }
        }
        }
    }

    preview?.let { m ->
        PreviewDialog(
            m = m,
            onDismiss = { preview = null },
            onNotThem = { vm.exclude(listOf(m.key)); preview = null },
            onAddRef = { vm.addMatchAsReference(m); preview = null },
            onDelete = { vm.delete(listOf(m.key)); preview = null },
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Thumb(m: Match, selected: Boolean, onClick: () -> Unit, onLongClick: () -> Unit) {
    Box(
        Modifier
            .padding(2.dp)
            .aspectRatio(1f)
            .clip(RoundedCornerShape(6.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        AsyncImage(
            model = imageModel(m.key),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Text(
            pct(m.score),
            color = Color.White,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier
                .align(Alignment.BottomStart)
                .background(Color.Black.copy(alpha = 0.6f))
                .padding(horizontal = 4.dp, vertical = 2.dp),
        )
        if (m.hidden) {
            Text(
                "HIDDEN",
                color = Color.Black,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .background(Color(0xFFFFC107))
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
        if (selected) {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.primary.copy(alpha = 0.4f)),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Check, "Selected", tint = Color.White) }
        }
    }
}

@Composable
private fun PreviewDialog(m: Match, onDismiss: () -> Unit, onNotThem: () -> Unit, onAddRef: () -> Unit, onDelete: () -> Unit) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.95f), shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(12.dp)) {
                Box {
                    AsyncImage(
                        model = imageModel(m.key),
                        contentDescription = null,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier.fillMaxWidth().heightIn(max = 460.dp),
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.align(Alignment.TopEnd).background(Color.Black.copy(alpha = 0.5f), CircleShape),
                    ) { Icon(Icons.Filled.Close, "Close", tint = Color.White) }
                }
                Spacer(Modifier.height(8.dp))
                Text("Match: ${pct(m.score)}" + if (m.hidden) "   HIDDEN FOLDER" else "", style = MaterialTheme.typography.titleSmall)
                if (m.path.isNotEmpty()) {
                    Text(m.path.removePrefix("/storage/emulated/0"), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = onNotThem) { Text("Not them") }
                    TextButton(onClick = onAddRef) { Text("Use as reference") }
                    TextButton(
                        onClick = onDelete,
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text("Delete") }
                }
            }
        }
    }
}

/** Bulk actions for the selected results, shown above the tab bar. */
@Composable
fun SelectionBar(vm: MainViewModel) {
    val ctx = LocalContext.current
    var confirmDelete by remember { mutableStateOf(false) }
    var askFolder by remember { mutableStateOf(false) }
    val count = vm.selected.size
    val stamp = remember { SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US).format(Date()) }

    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) {
            vm.export(vm.selected.toList(), uri)
            vm.clearSelection()
        }
    }

    Surface(tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = {
                vm.shareIntent(vm.selected.toList())?.let { ctx.startActivity(it) }
            }) { Text("Share") }
            TextButton(onClick = { askFolder = true }) { Text("Copy") }
            TextButton(onClick = { exportLauncher.launch("Face Finder $stamp.zip") }) { Text("Export") }
            TextButton(onClick = { vm.exclude(vm.selected.toList()) }) { Text("Not them") }
            Button(
                onClick = { confirmDelete = true },
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError,
                ),
            ) { Text("Delete $count") }
        }
    }

    if (confirmDelete) {
        val hidden = vm.matches.count { it.hidden && it.key in vm.selected }
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete $count photos?") },
            text = {
                Text(
                    "They are removed from this phone permanently" +
                        (if (hidden > 0) ", including $hidden from hidden folders" else "") +
                        ". Copies in Google Photos or other cloud backups are not touched." +
                        if (!vm.perms.allFiles) " Android will ask you to confirm." else ""
                )
            },
            confirmButton = {
                TextButton(
                    onClick = { confirmDelete = false; vm.delete(vm.selected.toList()) },
                    colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                ) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancel") } },
        )
    }

    if (askFolder) {
        var name by remember { mutableStateOf("Person $stamp") }
        AlertDialog(
            onDismissRequest = { askFolder = false },
            title = { Text("Copy $count photos") },
            text = {
                Column {
                    Text("They are copied into Pictures/Face Finder/ in a folder named:")
                    Spacer(Modifier.height(8.dp))
                    OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    askFolder = false
                    vm.copy(vm.selected.toList(), name)
                    vm.clearSelection()
                }) { Text("Copy") }
            },
            dismissButton = { TextButton(onClick = { askFolder = false }) { Text("Cancel") } },
        )
    }
}
