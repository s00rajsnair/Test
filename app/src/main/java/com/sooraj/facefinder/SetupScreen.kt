package com.sooraj.facefinder

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

private class SetupItem(val title: String, val why: String, val required: Boolean, val done: Boolean)

/**
 * First screen: asks for everything up front. "Grant all" walks through each missing item in turn:
 * Android's permission dialogs, then the settings pages that cannot be requested with a dialog.
 */
@Composable
fun SetupScreen(vm: MainViewModel) {
    val ctx = LocalContext.current
    val p = vm.perms
    var chainIdx by rememberSaveable { mutableIntStateOf(-1) }

    val photoLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        vm.refreshPerms()
    }
    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        vm.refreshPerms()
    }

    val items = listOf(
        SetupItem(
            "Photos", "To scan your gallery for faces. Choose \"Allow all\" so nothing is missed.",
            required = true, done = p.photos != PhotoAccess.NONE,
        ),
        SetupItem(
            "Notifications", "Shows the permanent progress notification while a scan runs.",
            required = true, done = p.notifications,
        ),
        SetupItem(
            "All files access", "Finds photos in hidden folders and deletes without asking for every photo.",
            required = false, done = p.allFiles,
        ),
        SetupItem(
            "No battery restrictions", "Stops Android from pausing long scans.",
            required = false, done = p.battery,
        ),
        SetupItem(
            if (isVivoFamily) "iQOO background permission" else "Phone's background settings",
            "iQOO/vivo phones kill background apps on their own. Allow Face Finder in the screen that opens " +
                "(Autostart or Background power consumption: Allow).",
            required = false, done = vm.backgroundVisited,
        ),
    )

    fun launch(i: Int) {
        when (i) {
            0 -> photoLauncher.launch(photoPermissions())
            1 -> if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            else openAppDetails(ctx)
            2 -> openAllFilesAccess(ctx)
            3 -> openBatteryExemption(ctx)
            4 -> {
                openOemBackgroundSettings(ctx)
                vm.markBackgroundVisited()
            }
        }
    }

    fun advance() {
        val next = (maxOf(chainIdx, 0) until items.size).firstOrNull { !items[it].done }
        if (next == null) {
            chainIdx = -1
        } else {
            chainIdx = next + 1
            launch(next)
        }
    }

    // Each permission dialog or settings page returns through onResume; continue the chain from there.
    LaunchedEffect(vm.resumeTick) {
        if (chainIdx >= 0) advance()
    }

    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier
                .fillMaxSize()
                .systemBarsPadding()
                .verticalScroll(rememberScrollState())
                .padding(20.dp)
        ) {
            Text("Face Finder", style = MaterialTheme.typography.headlineMedium)
            Spacer(Modifier.height(6.dp))
            Text(
                "Finds every photo of a person on this phone. Everything runs on the phone. " +
                    "The app has no internet permission, so your photos never leave it."
            )
            Spacer(Modifier.height(16.dp))
            Text("Allow these once:", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
            items.forEachIndexed { i, item ->
                Card(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                    Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            if (item.done) Icons.Filled.CheckCircle else Icons.Filled.Warning,
                            contentDescription = null,
                            tint = if (item.done) MaterialTheme.colorScheme.primary
                            else if (item.required) MaterialTheme.colorScheme.error
                            else MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(item.title + if (item.required) "" else " (recommended)", style = MaterialTheme.typography.titleSmall)
                            Hint(item.why)
                        }
                        if (!item.done || i == 4) {
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(onClick = { chainIdx = -1; launch(i) }) { Text(if (i >= 2) "Open" else "Allow") }
                        }
                    }
                }
            }
            if (p.photos == PhotoAccess.PARTIAL) {
                Spacer(Modifier.height(8.dp))
                Text(
                    "Only some photos are shared with the app. Tap Allow on Photos again and pick \"Allow all\".",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(
                    onClick = {
                        chainIdx = 0
                        advance()
                    },
                    modifier = Modifier.weight(1f),
                ) { Text("Grant all") }
                OutlinedButton(
                    onClick = { vm.finishSetup() },
                    enabled = p.required,
                    modifier = Modifier.weight(1f),
                ) { Text("Continue") }
            }
            Spacer(Modifier.height(8.dp))
            Hint("Continue unlocks once Photos and Notifications are allowed. You can fix the rest later from the Scan tab.")
        }
    }
}
