package com.example.dogfriendlog

import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.Room
import com.example.dogfriendlog.data.*
import com.example.dogfriendlog.ui.DogApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

internal class DogApplication : Application() {
    val settings by lazy { SettingsStore(this) }
    val backup by lazy { BackupService(repository, cacheDir, BuildConfig.VERSION_NAME) }
    val repository by lazy {
        DogRepository(
            Room.databaseBuilder(this, DogDatabase::class.java, "dog-friends.db").addMigrations(migration1To2, migration2To3).build(),
            PhotoFiles(this), clearNotice = { getSystemService(NotificationManager::class.java).cancel(it, BIRTHDAY_NOTIFICATION) },
        )
    }
}

internal class DogViewModel(application: Application) : AndroidViewModel(application) {
    val repository = (application as DogApplication).repository
    val settings = (application as DogApplication).settings
    val backup = (application as DogApplication).backup
    val preview = MutableStateFlow<ImportPreview?>(null)
    val importResult = MutableStateFlow<ImportResult?>(null)
    val state = repository.state
    val busy = MutableStateFlow(false)
    val error = MutableStateFlow<String?>(null)
    val preparingImport = MutableStateFlow(false)
    private var operation: Job? = null
    private var undoNotice: Job? = null

    fun cancelPreparation() {
        if (preparingImport.value) operation?.cancel()
    }
    init { perform { repository.load(); backup.cleanup() } }

    fun notice(snack: SnackbarHostState, encounterId: String, dogName: String) {
        undoNotice?.cancel()
        undoNotice = viewModelScope.launch {
            val result = snack.showSnackbar(
                message = "${dogName}との出会いを記録しました",
                actionLabel = "取り消す",
                withDismissAction = true,
                duration = SnackbarDuration.Long,
            )
            if (result == SnackbarResult.ActionPerformed) {
                // Replacing the displayed notice must not cancel an already-requested undo.
                viewModelScope.launch {
                    try { repository.deleteEncounter(encounterId) }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error.value = "取り消せませんでした。" }
                }
            }
        }
    }

    fun perform(
        errorMessage: String = "操作を完了できませんでした。入力内容、空き容量、同期保留の状態を確認してください。",
        action: suspend () -> Unit,
    ) {
        if (!busy.compareAndSet(expect = false, update = true)) return
        operation = viewModelScope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: BackupJsonTooLarge) { error.value = e.message }
            catch (_: Exception) { error.value = errorMessage }
            finally { busy.value = false }
        }
    }
}

class MainActivity : ComponentActivity() {
    private val notificationTap = MutableStateFlow(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        notificationTap.value = savedInstanceState == null && intent.action == BIRTHDAY_ROUTE
        setContent { DogApp(notificationTap = notificationTap) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (intent.action == BIRTHDAY_ROUTE) notificationTap.value = true
    }
}
