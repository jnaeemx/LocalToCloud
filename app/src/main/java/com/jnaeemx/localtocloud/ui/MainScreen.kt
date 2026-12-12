@file:OptIn(ExperimentalMaterial3Api::class)

package com.jnaeemx.localtocloud.ui

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.os.Build
import android.text.format.DateUtils
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.jnaeemx.localtocloud.BuildConfig
import com.jnaeemx.localtocloud.R
import com.jnaeemx.localtocloud.data.FolderPair
import com.jnaeemx.localtocloud.data.LogEntry
import com.jnaeemx.localtocloud.data.LogKind

@Composable
fun MainScreen(vm: MainViewModel) {
    val state by vm.state.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbar = remember { SnackbarHostState() }
    var tab by rememberSaveable { mutableStateOf(0) }
    var pendingRemoval by remember { mutableStateOf<FolderPair?>(null) }

    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) vm.onConsentResult(result.data)
    }
    val folderPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) vm.addFolder(uri)
    }
    val notificationPermission = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { }

    LaunchedEffect(Unit) {
        vm.consentRequests.collect { pending ->
            consentLauncher.launch(IntentSenderRequest.Builder(pending.intentSender).build())
        }
    }
    LaunchedEffect(Unit) {
        vm.messages.collect { m ->
            val text = if (m.arg != null) context.getString(m.id, m.arg) else context.getString(m.id)
            snackbar.showSnackbar(text)
        }
    }
    // Ask once for permission to show backup progress, after Drive is connected.
    LaunchedEffect(state.email) {
        if (state.email != null &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text(stringResource(R.string.app_name)) }) },
        bottomBar = {
            NavigationBar {
                NavigationBarItem(
                    selected = tab == 0,
                    onClick = { tab = 0 },
                    icon = { Icon(Icons.Filled.Home, contentDescription = null) },
                    label = { Text(stringResource(R.string.tab_folders)) },
                )
                NavigationBarItem(
                    selected = tab == 1,
                    onClick = { tab = 1 },
                    icon = { Icon(Icons.Filled.DateRange, contentDescription = null) },
                    label = { Text(stringResource(R.string.tab_activity)) },
                )
                NavigationBarItem(
                    selected = tab == 2,
                    onClick = { tab = 2 },
                    icon = { Icon(Icons.Filled.Settings, contentDescription = null) },
                    label = { Text(stringResource(R.string.tab_settings)) },
                )
            }
        },
        floatingActionButton = {
            if (tab == 0) {
                ExtendedFloatingActionButton(
                    onClick = { folderPicker.launch(null) },
                    icon = { Icon(Icons.Filled.Add, contentDescription = null) },
                    text = { Text(stringResource(R.string.add_folder)) },
                )
            }
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Box(
            Modifier
                .padding(padding)
                .fillMaxSize(),
        ) {
            when (tab) {
                0 -> FoldersTab(state, vm, onRemove = { pendingRemoval = it })
                1 -> ActivityTab(state.log)
                else -> SettingsTab(state, vm)
            }
        }
    }

    pendingRemoval?.let { pair ->
        AlertDialog(
            onDismissRequest = { pendingRemoval = null },
            title = { Text(stringResource(R.string.remove_folder_title)) },
            text = { Text(stringResource(R.string.remove_folder_body, pair.name)) },
            confirmButton = {
                TextButton(onClick = {
                    vm.removeFolder(pair)
                    pendingRemoval = null
                }) { Text(stringResource(R.string.remove)) }
            },
            dismissButton = {
                TextButton(onClick = { pendingRemoval = null }) { Text(stringResource(R.string.cancel)) }
            },
        )
    }
}

// ---------------- Folders ----------------

@Composable
private fun FoldersTab(state: UiState, vm: MainViewModel, onRemove: (FolderPair) -> Unit) {
    LazyColumn(
        contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 96.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (state.email == null || state.needsSignIn) {
            item {
                ConnectCard(reconnect = state.email != null) { vm.signIn() }
            }
        }
        if (state.email != null) {
            item { StatusCard(state, onSyncNow = { vm.syncNow() }) }
        }
        if (state.pairs.isEmpty()) {
            item { EmptyCard() }
        }
        items(state.pairs, key = { it.id }) { pair ->
            FolderCard(
                pair = pair,
                onToggle = { vm.setFolderEnabled(pair, it) },
                onRemove = { onRemove(pair) },
            )
        }
    }
}

@Composable
private fun ConnectCard(reconnect: Boolean, onClick: () -> Unit) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = stringResource(if (reconnect) R.string.needs_sign_in_banner else R.string.not_signed_in),
                style = MaterialTheme.typography.bodyLarge,
            )
            Spacer(Modifier.height(12.dp))
            Button(onClick = onClick) { Text(stringResource(R.string.sign_in)) }
        }
    }
}

@Composable
private fun StatusCard(state: UiState, onSyncNow: () -> Unit) {
    val s = state.status
    val text = when (s.kind) {
        StatusKind.RUNNING ->
            if (s.total > 0) stringResource(R.string.status_running, s.pairName, s.done, s.total)
            else stringResource(R.string.status_starting)
        StatusKind.WAITING ->
            stringResource(if (state.wifiOnly) R.string.status_waiting_wifi else R.string.status_waiting_network)
        StatusKind.DONE -> stringResource(R.string.status_done, s.uploaded, s.failed)
        StatusKind.IDLE -> stringResource(R.string.status_idle)
    }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(text, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                Spacer(Modifier.width(8.dp))
                FilledTonalButton(onClick = onSyncNow, enabled = s.kind != StatusKind.RUNNING) {
                    Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(stringResource(R.string.sync_now))
                }
            }
            if (s.kind == StatusKind.RUNNING) {
                Spacer(Modifier.height(12.dp))
                if (s.total > 0) {
                    LinearProgressIndicator(
                        progress = { s.done.toFloat() / s.total },
                        modifier = Modifier.fillMaxWidth(),
                    )
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }
    }
}

@Composable
private fun EmptyCard() {
    Column(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 8.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(stringResource(R.string.no_folders_title), style = MaterialTheme.typography.titleLarge)
        Spacer(Modifier.height(8.dp))
        Text(
            stringResource(R.string.no_folders_body),
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun FolderCard(pair: FolderPair, onToggle: (Boolean) -> Unit, onRemove: () -> Unit) {
    val subtitle = when {
        !pair.enabled -> stringResource(R.string.paused)
        pair.lastSyncAt == 0L -> stringResource(R.string.never_synced)
        else -> stringResource(
            R.string.last_synced,
            DateUtils.getRelativeTimeSpanString(
                pair.lastSyncAt, System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS,
            ).toString(),
        )
    }
    ElevatedCard(Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, top = 12.dp, bottom = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(pair.name, style = MaterialTheme.typography.titleMedium)
                Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    stringResource(R.string.files_in_drive, pair.fileCount),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = pair.enabled, onCheckedChange = onToggle)
            IconButton(onClick = onRemove) {
                Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.remove))
            }
        }
    }
}

// ---------------- Activity ----------------

@Composable
private fun ActivityTab(log: List<LogEntry>) {
    if (log.isEmpty()) {
        Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.activity_empty),
                textAlign = TextAlign.Center,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        return
    }
    LazyColumn(
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        items(log, key = { it.id }) { entry -> LogRow(entry) }
    }
}

@Composable
private fun LogRow(entry: LogEntry) {
    val context = LocalContext.current
    val isProblem = entry.kind == LogKind.ERROR || entry.kind == LogKind.FOLDER_ACCESS || entry.kind == LogKind.DRIVE_FULL
    val message = when (entry.kind) {
        LogKind.UPLOAD -> stringResource(R.string.log_uploaded, entry.message)
        LogKind.ERROR -> stringResource(R.string.log_error, entry.message)
        LogKind.DONE -> {
            val parts = entry.message.split("|")
            stringResource(
                R.string.log_done,
                parts.getOrNull(0)?.toIntOrNull() ?: 0,
                parts.getOrNull(1)?.toIntOrNull() ?: 0,
            )
        }
        LogKind.FOLDER_ACCESS -> stringResource(R.string.log_folder_access)
        LogKind.DRIVE_FULL -> stringResource(R.string.log_drive_full)
        else -> entry.message
    }
    val time = DateUtils.formatDateTime(
        context, entry.time,
        DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH,
    )
    Row(verticalAlignment = Alignment.Top) {
        Icon(
            imageVector = when {
                isProblem -> Icons.Filled.Warning
                entry.kind == LogKind.UPLOAD -> Icons.Filled.CheckCircle
                else -> Icons.Filled.Info
            },
            contentDescription = null,
            tint = if (isProblem) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(20.dp),
        )
        Spacer(Modifier.width(12.dp))
        Column {
            Text(message, style = MaterialTheme.typography.bodyMedium)
            Text(
                listOfNotNull(entry.pairName, time).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

// ---------------- Settings ----------------

@Composable
private fun SettingsTab(state: UiState, vm: MainViewModel) {
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SectionTitle(stringResource(R.string.settings_account))
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp)) {
                Text(
                    if (state.email != null) stringResource(R.string.signed_in_as, state.email)
                    else stringResource(R.string.not_signed_in),
                )
                Spacer(Modifier.height(12.dp))
                if (state.email == null) {
                    Button(onClick = { vm.signIn() }) { Text(stringResource(R.string.sign_in)) }
                } else {
                    OutlinedButton(onClick = { vm.signIn(switchAccount = true) }) {
                        Text(stringResource(R.string.switch_account))
                    }
                }
            }
        }

        SectionTitle(stringResource(R.string.settings_connection))
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(vertical = 8.dp)) {
                SwitchRow(
                    title = stringResource(R.string.settings_wifi_only),
                    description = stringResource(R.string.settings_wifi_only_desc),
                    checked = state.wifiOnly,
                    onChange = vm::setWifiOnly,
                )
                SwitchRow(
                    title = stringResource(R.string.settings_charging_only),
                    description = stringResource(R.string.settings_charging_only_desc),
                    checked = state.chargingOnly,
                    onChange = vm::setChargingOnly,
                )
            }
        }

        SectionTitle(stringResource(R.string.settings_schedule))
        Row(
            Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val options = listOf(
                15 to R.string.interval_15m,
                60 to R.string.interval_1h,
                360 to R.string.interval_6h,
                1440 to R.string.interval_24h,
            )
            for ((minutes, label) in options) {
                FilterChip(
                    selected = state.intervalMinutes == minutes,
                    onClick = { vm.setInterval(minutes) },
                    label = { Text(stringResource(label)) },
                )
            }
        }

        SectionTitle(stringResource(R.string.settings_about))
        Text(stringResource(R.string.about_privacy), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.about_no_delete), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.about_drive_folder), style = MaterialTheme.typography.bodyMedium)
        Text(
            stringResource(R.string.version, BuildConfig.VERSION_NAME),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 8.dp),
    )
}

@Composable
private fun SwitchRow(title: String, description: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable { onChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(description, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.width(12.dp))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
