package com.sooraj.facefinder

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

/** People tab: the list of profiles, or one person's page when a profile is open. */
@Composable
fun PeopleTab(vm: MainViewModel, pad: PaddingValues) {
    val open = vm.openProfile
    if (open != null) {
        BackHandler { if (vm.selected.isNotEmpty()) vm.clearSelection() else vm.closeProfile() }
        ProfileScreen(vm, open, pad)
    } else {
        PeopleList(vm, pad)
    }
}

@Composable
private fun PeopleList(vm: MainViewModel, pad: PaddingValues) {
    val p by vm.progress.collectAsState()
    var creating by remember { mutableStateOf(false) }

    LazyColumn(
        Modifier.padding(pad).fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item {
            Text("People", style = MaterialTheme.typography.headlineSmall)
            Spacer(Modifier.height(4.dp))
            Hint(
                if (p.running) "Scan ${p.percent}% done. Counts grow as more photos are scanned."
                else "Open a person to see every photo of them on this phone."
            )
        }
        items(vm.profiles, key = { it.id }) { profile ->
            Card(Modifier.fillMaxWidth().clickable { vm.openProfile(profile.id) }) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(profile, 52)
                    Spacer(Modifier.width(14.dp))
                    Column(Modifier.weight(1f)) {
                        Text(profile.name, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(
                            when {
                                profile.refs.isEmpty() -> "No reference photos yet"
                                else -> "${vm.matchCount(profile)} photos, ${profile.refs.size} reference${if (profile.refs.size == 1) "" else "s"}"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Icon(Icons.Filled.KeyboardArrowRight, null)
                }
            }
        }
        item {
            Button(onClick = { creating = true }, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Filled.Add, null)
                Text("  New person")
            }
            if (vm.profiles.isEmpty()) {
                Spacer(Modifier.height(8.dp))
                Hint("Start with yourself: create a profile called \"Me\" and add 3 to 5 photos of your face.")
            }
        }
    }

    if (creating) {
        TextInputDialog(
            title = "New person",
            label = "Name",
            initial = if (vm.profiles.isEmpty()) "Me" else "",
            confirm = "Create",
            onConfirm = { name ->
                creating = false
                vm.createProfile(name)
            },
            onDismiss = { creating = false },
        )
    }
}

@Composable
fun Avatar(profile: Profile, sizeDp: Int) {
    val ref = profile.refs.firstOrNull()
    if (ref != null) {
        AsyncImage(
            model = ref.file,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(sizeDp.dp).clip(CircleShape),
        )
    } else {
        Box(
            Modifier.size(sizeDp.dp).clip(CircleShape).background(MaterialTheme.colorScheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                profile.name.take(1).uppercase(),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
        }
    }
}

/** One person: reference faces (input) on top, every matching photo (output) below. */
@Composable
private fun ProfileScreen(vm: MainViewModel, profile: Profile, pad: PaddingValues) {
    val p by vm.progress.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        vm.addReferencePhotos(profile.id, uris)
    }
    var renaming by remember { mutableStateOf(false) }
    var confirmDeleteProfile by remember { mutableStateOf(false) }
    var preview by remember { mutableStateOf<Match?>(null) }
    var confirmDeleteOne by remember { mutableStateOf<Match?>(null) }

    val all = vm.matchesByProfile[profile.id] ?: emptyList()
    val visibleAll = all.filter { it.score >= profile.threshold }
    val shown = vm.visibleMatches(profile)
    val selecting = vm.selected.isNotEmpty()
    val full = GridItemSpan(3)

    LazyVerticalGrid(
        columns = GridCells.Fixed(3),
        modifier = Modifier.padding(pad).fillMaxSize(),
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp),
    ) {
        // Header
        item(span = { full }) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { vm.closeProfile() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
                Avatar(profile, 40)
                Spacer(Modifier.width(10.dp))
                Text(
                    profile.name,
                    style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                IconButton(onClick = { renaming = true }) { Icon(Icons.Filled.Edit, "Rename") }
                IconButton(onClick = { confirmDeleteProfile = true }) { Icon(Icons.Filled.Delete, "Delete profile") }
            }
        }

        // Input: reference faces
        item(span = { full }) {
            Card(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                Column(Modifier.padding(12.dp)) {
                    SectionTitle("Reference faces (${profile.refs.size})")
                    Hint("3 to 5 clear photos from different angles and years find the most.")
                    Spacer(Modifier.height(8.dp))
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        item {
                            Box(
                                Modifier
                                    .size(64.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primaryContainer)
                                    .clickable { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                                contentAlignment = Alignment.Center,
                            ) { Icon(Icons.Filled.Add, "Add photos", tint = MaterialTheme.colorScheme.onPrimaryContainer) }
                        }
                        items(profile.refs, key = { it.id }) { ref ->
                            Box(Modifier.size(64.dp)) {
                                AsyncImage(
                                    model = ref.file,
                                    contentDescription = "Reference face",
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier.fillMaxSize().clip(CircleShape),
                                )
                                Box(
                                    Modifier
                                        .align(Alignment.TopEnd)
                                        .size(22.dp)
                                        .clip(CircleShape)
                                        .background(Color.Black.copy(alpha = 0.6f))
                                        .clickable { vm.removeRef(profile.id, ref) },
                                    contentAlignment = Alignment.Center,
                                ) { Icon(Icons.Filled.Close, "Remove", tint = Color.White, modifier = Modifier.size(14.dp)) }
                            }
                        }
                    }
                }
            }
        }

        if (profile.refs.isNotEmpty()) {
            // Output controls
            item(span = { full }) {
                Column(Modifier.padding(horizontal = 4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${visibleAll.size} photos", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        if (profile.excluded.isNotEmpty()) {
                            TextButton(onClick = { vm.resetExcluded(profile.id) }) { Text("Restore ${profile.excluded.size} hidden") }
                        }
                    }
                    if (p.running) Hint("Scan ${p.percent}% done. More photos appear as it runs.")
                    else if (vm.indexed == 0) Hint("Nothing scanned yet. Start a scan in the Scan tab.")
                    Text("Match strictness: ${pct(profile.threshold)}", style = MaterialTheme.typography.titleSmall)
                    Slider(
                        value = profile.threshold,
                        onValueChange = { vm.updateThreshold(profile.id, it) },
                        onValueChangeFinished = { vm.commitThreshold() },
                        valueRange = 0.35f..0.85f,
                    )
                    Hint("Raise it if strangers show up, lower it if photos are missing.")
                    Spacer(Modifier.height(6.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = vm.resultFilter == 0, onClick = { vm.resultFilter = 0 }, label = { Text("All ${visibleAll.size}") })
                        FilterChip(selected = vm.resultFilter == 1, onClick = { vm.resultFilter = 1 }, label = { Text("Gallery ${visibleAll.count { !it.hidden }}") })
                        FilterChip(selected = vm.resultFilter == 2, onClick = { vm.resultFilter = 2 }, label = { Text("Hidden ${visibleAll.count { it.hidden }}") })
                    }
                    if (shown.isNotEmpty()) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Hint(if (selecting) "${vm.selected.size} selected" else "Tap to view, long press to select.")
                            Spacer(Modifier.weight(1f))
                            if (selecting) TextButton(onClick = { vm.clearSelection() }) { Text("Clear") }
                            TextButton(onClick = { vm.selectAll(shown.map { it.key }) }) { Text("Select all") }
                        }
                    }
                }
            }
            if (shown.isEmpty()) {
                item(span = { full }) {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        Hint(if (p.running) "Matches appear here as the scan finds them." else "No photos at this strictness. Lower it or add more reference photos.")
                    }
                }
            }
            items(shown, key = { it.key }) { m ->
                PhotoTile(
                    key = m.key,
                    selected = m.key in vm.selected,
                    bottomLabel = pct(m.score),
                    hidden = m.hidden,
                    onClick = { if (selecting) vm.toggle(m.key) else preview = m },
                    onLongClick = { vm.toggle(m.key) },
                )
            }
        } else {
            item(span = { full }) {
                Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                    Hint("Tap + to add photos of ${profile.name}. If a photo has several people, you pick the right face.")
                }
            }
        }
    }

    preview?.let { m ->
        PhotoPreview(
            key = m.key,
            title = "Match: ${pct(m.score)}" + if (m.hidden) "   HIDDEN FOLDER" else "",
            path = m.path,
            onDismiss = { preview = null },
        ) {
            TextButton(onClick = { vm.exclude(profile.id, listOf(m.key)); preview = null }) { Text("Not them") }
            TextButton(onClick = { vm.addMatchAsReference(profile.id, m); preview = null }) { Text("Use as ref") }
            TextButton(
                onClick = { confirmDeleteOne = m; preview = null },
                colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
            ) { Text("Delete") }
        }
    }
    confirmDeleteOne?.let { m ->
        DeleteConfirmDialog(1, if (m.hidden) 1 else 0, vm.perms.allFiles, onConfirm = {
            confirmDeleteOne = null
            vm.delete(listOf(m.key))
        }, onDismiss = { confirmDeleteOne = null })
    }
    if (renaming) {
        TextInputDialog("Rename", "Name", profile.name, "Save", onConfirm = {
            renaming = false
            vm.renameProfile(profile.id, it)
        }, onDismiss = { renaming = false })
    }
    if (confirmDeleteProfile) {
        AlertDialog(
            onDismissRequest = { confirmDeleteProfile = false },
            title = { Text("Delete ${profile.name}'s profile?") },
            text = { Text("Only the profile and its reference faces are removed. No photos are deleted.") },
            confirmButton = {
                TextButton(onClick = { confirmDeleteProfile = false; vm.deleteProfile(profile.id) }) { Text("Delete profile") }
            },
            dismissButton = { TextButton(onClick = { confirmDeleteProfile = false }) { Text("Cancel") } },
        )
    }
}
