package com.jnaeemx.localtocloud.ui

import android.app.Application
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import androidx.annotation.StringRes
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.Observer
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.jnaeemx.localtocloud.R
import com.jnaeemx.localtocloud.data.AppDatabase
import com.jnaeemx.localtocloud.data.AppSettings
import com.jnaeemx.localtocloud.data.FolderPair
import com.jnaeemx.localtocloud.data.LogEntry
import com.jnaeemx.localtocloud.drive.DriveClient
import com.jnaeemx.localtocloud.drive.GoogleAuth
import com.jnaeemx.localtocloud.sync.SyncScheduler
import com.jnaeemx.localtocloud.sync.SyncWorker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class StatusKind { IDLE, WAITING, RUNNING, DONE }

data class SyncStatus(
    val kind: StatusKind = StatusKind.IDLE,
    val pairName: String = "",
    val done: Int = 0,
    val total: Int = 0,
    val uploaded: Int = 0,
    val failed: Int = 0,
)

data class UiState(
    val email: String? = null,
    val needsSignIn: Boolean = false,
    val pairs: List<FolderPair> = emptyList(),
    val log: List<LogEntry> = emptyList(),
    val wifiOnly: Boolean = true,
    val chargingOnly: Boolean = false,
    val intervalMinutes: Int = 60,
    val status: SyncStatus = SyncStatus(),
)

data class UiMessage(@StringRes val id: Int, val arg: String? = null)

class MainViewModel(app: Application) : AndroidViewModel(app) {

    private val db = AppDatabase.get(app)
    private val settings = AppSettings(app)
    private val workManager = WorkManager.getInstance(app)

    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state.asStateFlow()

    private val _messages = MutableSharedFlow<UiMessage>(extraBufferCapacity = 4)
    val messages: SharedFlow<UiMessage> = _messages.asSharedFlow()

    /** Google screens (account picker, permission) the activity must show. */
    private val _consentRequests = MutableSharedFlow<PendingIntent>(extraBufferCapacity = 1)
    val consentRequests: SharedFlow<PendingIntent> = _consentRequests.asSharedFlow()

    private var nowInfo: WorkInfo? = null
    private var periodicInfo: WorkInfo? = null
    private val nowObserver = Observer<List<WorkInfo>> { nowInfo = it.lastOrNull(); onWorkChanged() }
    private val periodicObserver = Observer<List<WorkInfo>> { periodicInfo = it.lastOrNull(); onWorkChanged() }

    init {
        workManager.getWorkInfosForUniqueWorkLiveData(SyncScheduler.NOW).observeForever(nowObserver)
        workManager.getWorkInfosForUniqueWorkLiveData(SyncScheduler.PERIODIC).observeForever(periodicObserver)
        refresh()
    }

    override fun onCleared() {
        workManager.getWorkInfosForUniqueWorkLiveData(SyncScheduler.NOW).removeObserver(nowObserver)
        workManager.getWorkInfosForUniqueWorkLiveData(SyncScheduler.PERIODIC).removeObserver(periodicObserver)
    }

    fun refresh() {
        viewModelScope.launch {
            val data = withContext(Dispatchers.IO) { db.pairs() to db.recentLog() }
            _state.update {
                it.copy(
                    email = settings.accountEmail,
                    needsSignIn = settings.needsSignIn,
                    pairs = data.first,
                    log = data.second,
                    wifiOnly = settings.wifiOnly,
                    chargingOnly = settings.chargingOnly,
                    intervalMinutes = settings.intervalMinutes,
                )
            }
        }
    }

    private fun onWorkChanged() {
        val now = nowInfo
        val running = listOfNotNull(now, periodicInfo).firstOrNull { it.state == WorkInfo.State.RUNNING }
        val status = when {
            running != null -> SyncStatus(
                kind = StatusKind.RUNNING,
                pairName = running.progress.getString(SyncWorker.KEY_PAIR) ?: "",
                done = running.progress.getInt(SyncWorker.KEY_DONE, 0),
                total = running.progress.getInt(SyncWorker.KEY_TOTAL, 0),
            )
            now != null && now.state == WorkInfo.State.ENQUEUED -> SyncStatus(kind = StatusKind.WAITING)
            now != null && now.state == WorkInfo.State.SUCCEEDED -> SyncStatus(
                kind = StatusKind.DONE,
                uploaded = now.outputData.getInt(SyncWorker.KEY_UPLOADED, 0),
                failed = now.outputData.getInt(SyncWorker.KEY_FAILED, 0),
            )
            else -> SyncStatus()
        }
        _state.update { it.copy(status = status) }
        refresh()
    }

    // ---- Google account ----

    fun signIn(switchAccount: Boolean = false) {
        viewModelScope.launch {
            try {
                val email = if (switchAccount) null else settings.accountEmail
                val result = GoogleAuth.authorize(getApplication<Application>(), email)
                val pending = result.pendingIntent
                if (result.hasResolution() && pending != null) {
                    _consentRequests.emit(pending)
                } else {
                    finishSignIn(result.accessToken)
                }
            } catch (e: ApiException) {
                if (e.statusCode == CommonStatusCodes.DEVELOPER_ERROR) {
                    _messages.emit(UiMessage(R.string.sign_in_not_set_up))
                } else {
                    _messages.emit(UiMessage(R.string.sign_in_failed, e.message ?: e.statusCode.toString()))
                }
            } catch (e: Exception) {
                _messages.emit(UiMessage(R.string.sign_in_failed, e.message ?: e.javaClass.simpleName))
            }
        }
    }

    fun onConsentResult(data: Intent?) {
        viewModelScope.launch {
            try {
                val result = Identity.getAuthorizationClient(getApplication<Application>())
                    .getAuthorizationResultFromIntent(data)
                finishSignIn(result.accessToken)
            } catch (e: Exception) {
                _messages.emit(UiMessage(R.string.sign_in_failed, e.message ?: e.javaClass.simpleName))
            }
        }
    }

    private suspend fun finishSignIn(token: String?) {
        if (token == null) {
            _messages.emit(UiMessage(R.string.sign_in_failed, "no token"))
            return
        }
        val email = withContext(Dispatchers.IO) { DriveClient(token).userEmail() }
        if (email == null) {
            _messages.emit(UiMessage(R.string.sign_in_failed, "no account email"))
            return
        }
        settings.accountEmail = email
        settings.needsSignIn = false
        SyncScheduler.schedule(getApplication<Application>())
        if (_state.value.pairs.isNotEmpty()) SyncScheduler.syncNow(getApplication<Application>())
        refresh()
    }

    // ---- Folders ----

    fun addFolder(uri: Uri) {
        viewModelScope.launch {
            val app = getApplication<Application>()
            val pairs = withContext(Dispatchers.IO) { db.pairs() }
            if (pairs.any { it.treeUri == uri.toString() }) {
                _messages.emit(UiMessage(R.string.folder_already_added))
                return@launch
            }
            try {
                app.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            } catch (e: SecurityException) {
                _messages.emit(UiMessage(R.string.log_folder_access))
                return@launch
            }
            val base = withContext(Dispatchers.IO) { folderName(uri) } ?: "Folder"
            val taken = pairs.map { it.name }.toSet()
            var name = base
            var n = 2
            while (name in taken) {
                name = "$base ($n)"
                n++
            }
            withContext(Dispatchers.IO) { db.addPair(name, uri.toString()) }
            _messages.emit(UiMessage(R.string.folder_added, name))
            refresh()
            if (settings.accountEmail != null) SyncScheduler.syncNow(app)
        }
    }

    private fun folderName(tree: Uri): String? = try {
        val doc = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
        getApplication<Application>().contentResolver.query(
            doc, arrayOf(DocumentsContract.Document.COLUMN_DISPLAY_NAME), null, null, null,
        )?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
    } catch (e: Exception) {
        null
    }

    fun removeFolder(pair: FolderPair) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { db.deletePair(pair.id) }
            try {
                getApplication<Application>().contentResolver.releasePersistableUriPermission(
                    Uri.parse(pair.treeUri), Intent.FLAG_GRANT_READ_URI_PERMISSION,
                )
            } catch (e: SecurityException) {
                // Already gone.
            }
            _messages.emit(UiMessage(R.string.folder_removed, pair.name))
            refresh()
        }
    }

    fun setFolderEnabled(pair: FolderPair, enabled: Boolean) {
        viewModelScope.launch {
            withContext(Dispatchers.IO) { db.setPairEnabled(pair.id, enabled) }
            refresh()
        }
    }

    // ---- Backup and settings ----

    fun syncNow() {
        if (settings.accountEmail == null) {
            _messages.tryEmit(UiMessage(R.string.connect_first))
            return
        }
        SyncScheduler.syncNow(getApplication<Application>())
    }

    fun setWifiOnly(value: Boolean) {
        settings.wifiOnly = value
        settingsChanged()
    }

    fun setChargingOnly(value: Boolean) {
        settings.chargingOnly = value
        settingsChanged()
    }

    fun setInterval(minutes: Int) {
        settings.intervalMinutes = minutes
        settingsChanged()
    }

    private fun settingsChanged() {
        if (settings.accountEmail != null) SyncScheduler.schedule(getApplication<Application>())
        refresh()
    }
}
