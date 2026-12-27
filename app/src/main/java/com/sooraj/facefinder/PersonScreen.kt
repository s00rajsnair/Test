package com.sooraj.facefinder

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage

/** Tab 1, the input: photos of the person to look for. */
@Composable
fun PersonScreen(vm: MainViewModel, pad: PaddingValues) {
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(10)) { uris ->
        vm.addReferencePhotos(uris)
    }
    var confirmClear by remember { mutableStateOf(false) }
    val p by vm.progress.collectAsState()
    val full = GridItemSpan(4)

    LazyVerticalGrid(
        columns = GridCells.Fixed(4),
        modifier = Modifier.padding(pad).fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        item(span = { full }) {
            Column {
                Text("Who are you looking for?", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(4.dp))
                Hint(
                    "Add 3 to 5 clear photos of the person, from different angles and times if you can. " +
                        "More references find more photos. If a photo has several people, you will pick the right face."
                )
            }
        }
        item(span = { full }) {
            Button(
                onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Filled.Add, null)
                Text("  Add photos of the person")
            }
        }
        if (vm.refs.isNotEmpty()) {
            item(span = { full }) { SectionTitle("Reference faces (${vm.refs.size})") }
            items(vm.refs, key = { it.id }) { ref ->
                Box(Modifier.aspectRatio(1f)) {
                    AsyncImage(
                        model = ref.file,
                        contentDescription = "Reference face",
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().clip(CircleShape),
                    )
                    IconButton(
                        onClick = { vm.removeRef(ref) },
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .size(26.dp)
                            .background(Color.Black.copy(alpha = 0.55f), CircleShape),
                    ) { Icon(Icons.Filled.Close, "Remove", tint = Color.White, modifier = Modifier.size(16.dp)) }
                }
            }
            item(span = { full }) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(14.dp)) {
                        val n = vm.matches.count { it.score >= vm.threshold }
                        Text("$n matching photos so far", style = MaterialTheme.typography.titleMedium)
                        Hint(
                            when {
                                p.running -> "The scan is still running, so more will appear."
                                vm.indexed == 0 -> "Run a scan in the Scan tab to search your photos."
                                else -> "Searched ${vm.indexed} photos."
                            }
                        )
                        Spacer(Modifier.height(10.dp))
                        Button(onClick = { vm.tab = if (vm.indexed == 0 && !p.running) 1 else 2 }, modifier = Modifier.fillMaxWidth()) {
                            Text(if (vm.indexed == 0 && !p.running) "Go to Scan" else "See results")
                        }
                    }
                }
            }
            item(span = { full }) {
                OutlinedButton(onClick = { confirmClear = true }, modifier = Modifier.fillMaxWidth()) {
                    Text("Start over with a different person")
                }
            }
        } else {
            item(span = { full }) {
                Box(Modifier.fillMaxWidth().padding(vertical = 40.dp), contentAlignment = Alignment.Center) {
                    Hint("No reference photos yet.")
                }
            }
        }
    }

    if (confirmClear) {
        AlertDialog(
            onDismissRequest = { confirmClear = false },
            title = { Text("Start over?") },
            text = { Text("Removes the reference faces and the \"not this person\" list. Your photos and the scan index are kept.") },
            confirmButton = {
                TextButton(onClick = { vm.clearPerson(); confirmClear = false }) { Text("Start over") }
            },
            dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } },
        )
    }
}
