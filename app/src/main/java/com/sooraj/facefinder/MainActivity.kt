package com.sooraj.facefinder

import android.app.Activity
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Face
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    private val vm: MainViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { FaceFinderTheme { Root(vm) } }
    }

    override fun onResume() {
        super.onResume()
        vm.onResume()
    }
}

@Composable
fun FaceFinderTheme(content: @Composable () -> Unit) {
    val ctx = LocalContext.current
    val dark = isSystemInDarkTheme()
    val scheme = when {
        Build.VERSION.SDK_INT >= 31 && dark -> dynamicDarkColorScheme(ctx)
        Build.VERSION.SDK_INT >= 31 -> dynamicLightColorScheme(ctx)
        dark -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
fun Root(vm: MainViewModel) {
    if (!vm.setupDone) SetupScreen(vm) else MainScreen(vm)
    vm.busy?.let { BusyDialog(it, onCancel = vm::cancelBusy) }
    vm.facePick?.let { FacePickDialog(it, onPick = vm::pickFace, onSkip = vm::skipFacePick) }
}

@Composable
fun MainScreen(vm: MainViewModel) {
    val snackbar = remember { SnackbarHostState() }
    val progress by vm.progress.collectAsState()

    val deleteLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { r -> vm.onSystemDeleteResult(r.resultCode == Activity.RESULT_OK) }
    LaunchedEffect(vm.deleteRequest) {
        vm.takeDeleteRequest()?.let { deleteLauncher.launch(it) }
    }
    LaunchedEffect(vm.message) {
        val m = vm.message ?: return@LaunchedEffect
        snackbar.showSnackbar(m)
        vm.clearMessage()
    }
    BackHandler(enabled = vm.tab == 2 && vm.selected.isNotEmpty()) { vm.clearSelection() }

    val resultCount = if (vm.refs.isEmpty()) 0 else vm.matches.count { it.score >= vm.threshold }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbar) },
        bottomBar = {
            Column {
                if (vm.tab == 2 && vm.selected.isNotEmpty()) SelectionBar(vm)
                NavigationBar {
                    NavigationBarItem(
                        selected = vm.tab == 0,
                        onClick = { vm.tab = 0 },
                        icon = { Icon(Icons.Filled.Face, null) },
                        label = { Text("1 Person") },
                    )
                    NavigationBarItem(
                        selected = vm.tab == 1,
                        onClick = { vm.tab = 1 },
                        icon = {
                            BadgedBox(badge = { if (progress.running) Badge { Text("${progress.percent}%") } }) {
                                Icon(Icons.Filled.Refresh, null)
                            }
                        },
                        label = { Text("2 Scan") },
                    )
                    NavigationBarItem(
                        selected = vm.tab == 2,
                        onClick = { vm.tab = 2 },
                        icon = {
                            BadgedBox(badge = { if (resultCount > 0) Badge { Text(if (resultCount > 999) "999+" else "$resultCount") } }) {
                                Icon(Icons.AutoMirrored.Filled.List, null)
                            }
                        },
                        label = { Text("3 Results") },
                    )
                }
            }
        },
    ) { pad ->
        when (vm.tab) {
            0 -> PersonScreen(vm, pad)
            1 -> ScanScreen(vm, pad)
            else -> ResultsScreen(vm, pad)
        }
    }
}

@Composable
fun BusyDialog(b: Busy, onCancel: () -> Unit) {
    AlertDialog(
        onDismissRequest = {},
        confirmButton = {
            if (b.cancellable) TextButton(onClick = onCancel) { Text("Stop") }
        },
        title = { Text(b.label) },
        text = {
            Column {
                LinearProgressIndicator(
                    progress = { if (b.total > 0) b.done.toFloat() / b.total else 0f },
                    modifier = Modifier.fillMaxWidth(),
                )
                Spacer(Modifier.height(8.dp))
                Text("${b.done} of ${b.total}")
            }
        },
    )
}

@Composable
fun FacePickDialog(pick: FacePick, onPick: (DetectedFace) -> Unit, onSkip: () -> Unit) {
    AlertDialog(
        onDismissRequest = onSkip,
        confirmButton = { TextButton(onClick = onSkip) { Text("Skip this photo") } },
        title = { Text("Which one is the person?") },
        text = {
            Column {
                Text("This photo has ${pick.faces.size} faces. Tap the right one.")
                Spacer(Modifier.height(12.dp))
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(pick.faces) { f ->
                        val bmp = f.crop
                        if (bmp != null) {
                            Image(
                                bitmap = bmp.asImageBitmap(),
                                contentDescription = "Face",
                                contentScale = ContentScale.Crop,
                                modifier = Modifier
                                    .size(96.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .clickable { onPick(f) },
                            )
                        }
                    }
                }
            }
        },
    )
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.titleMedium, modifier = modifier.padding(vertical = 4.dp))
}

@Composable
fun Hint(text: String) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
fun RowSpaced(content: @Composable () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { content() }
}
