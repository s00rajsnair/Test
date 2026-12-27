package com.sooraj.facefinder

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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

fun pct(x: Float) = "${(x * 100).roundToInt()}%"

fun shortPath(path: String) = path.removePrefix("/storage/emulated/0")

/** Square photo tile with optional corner labels and a selection overlay. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PhotoTile(
    key: String,
    selected: Boolean,
    bottomLabel: String?,
    hidden: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
    topEndLabel: String? = null,
) {
    Box(
        modifier
            .padding(2.dp)
            .aspectRatio(1f)
            .clip(RoundedCornerShape(6.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
    ) {
        AsyncImage(
            model = imageModel(key),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        if (bottomLabel != null) {
            Text(
                bottomLabel,
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .background(Color.Black.copy(alpha = 0.6f))
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
        if (hidden) {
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
        if (topEndLabel != null) {
            Text(
                topEndLabel,
                color = Color.White,
                style = MaterialTheme.typography.labelSmall,
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .background(Color(0xFF2E7D32))
                    .padding(horizontal = 4.dp, vertical = 2.dp),
            )
        }
        if (selected) {
            Box(
                Modifier.fillMaxSize().background(MaterialTheme.colorScheme.error.copy(alpha = 0.35f)),
                contentAlignment = Alignment.Center,
            ) { Icon(Icons.Filled.Check, "Selected", tint = Color.White) }
        }
    }
}

/** Full-size view of one photo with a row of actions. */
@Composable
fun PhotoPreview(
    key: String,
    title: String,
    path: String,
    onDismiss: () -> Unit,
    actions: @Composable () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxWidth(0.95f), shape = RoundedCornerShape(14.dp)) {
            Column(Modifier.padding(12.dp)) {
                Box {
                    AsyncImage(
                        model = imageModel(key),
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
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (path.isNotEmpty()) {
                    Text(shortPath(path), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) { actions() }
            }
        }
    }
}

@Composable
fun DeleteConfirmDialog(count: Int, hidden: Int, allFiles: Boolean, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (count == 1) "Delete this photo?" else "Delete $count photos?") },
        text = {
            Text(
                "Removed from this phone permanently" +
                    (if (hidden > 0) ", including $hidden from hidden folders" else "") +
                    ". Copies in Google Photos or other cloud backups are not touched." +
                    if (!allFiles) " Android will ask you to confirm." else ""
            )
        },
        confirmButton = {
            TextButton(
                onClick = onConfirm,
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Delete") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

@Composable
fun TextInputDialog(title: String, label: String, initial: String, confirm: String, onConfirm: (String) -> Unit, onDismiss: () -> Unit) {
    var text by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = {
            Column {
                Text(label)
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(value = text, onValueChange = { text = it }, singleLine = true)
            }
        },
        confirmButton = { TextButton(onClick = { onConfirm(text) }, enabled = text.isNotBlank()) { Text(confirm) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
    )
}

/** Bulk actions for a person's selected photos, shown above the tab bar. */
@Composable
fun ResultActionsBar(vm: MainViewModel, profile: Profile) {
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
            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = { vm.shareIntent(vm.selected.toList())?.let { ctx.startActivity(it) } }) { Text("Share") }
            TextButton(onClick = { askFolder = true }) { Text("Copy") }
            TextButton(onClick = { exportLauncher.launch("${profile.name} $stamp.zip") }) { Text("Export") }
            TextButton(onClick = { vm.exclude(profile.id, vm.selected.toList()) }) { Text("Not them") }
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
        val hidden = vm.selected.count { !isMediaKey(it) }
        DeleteConfirmDialog(count, hidden, vm.perms.allFiles, onConfirm = {
            confirmDelete = false
            vm.delete(vm.selected.toList())
        }, onDismiss = { confirmDelete = false })
    }
    if (askFolder) {
        TextInputDialog(
            title = "Copy $count photos",
            label = "Copied into Pictures/Face Finder/ in a folder named:",
            initial = "${profile.name} $stamp",
            confirm = "Copy",
            onConfirm = { name ->
                askFolder = false
                vm.copy(vm.selected.toList(), name)
                vm.clearSelection()
            },
            onDismiss = { askFolder = false },
        )
    }
}

/** Bulk delete for selected duplicates. */
@Composable
fun DuplicateActionsBar(vm: MainViewModel) {
    var confirmDelete by remember { mutableStateOf(false) }
    val count = vm.dupSelected.size
    val bytes = vm.dupGroups.flatMap { it.items }.filter { it.key in vm.dupSelected }.distinctBy { it.key }.sumOf { it.size }
    Surface(tonalElevation = 3.dp) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("$count selected, ${formatBytes(bytes)}", modifier = Modifier.weight(1f))
            TextButton(onClick = { vm.clearDupSelection() }) { Text("Clear") }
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
        val hidden = vm.dupSelected.count { !isMediaKey(it) }
        DeleteConfirmDialog(count, hidden, vm.perms.allFiles, onConfirm = {
            confirmDelete = false
            vm.delete(vm.dupSelected.toList())
        }, onDismiss = { confirmDelete = false })
    }
}
