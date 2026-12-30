package com.huangguo.drama

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color as AndroidColor
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.huangguo.drama.comic.ComicLink
import com.huangguo.drama.ui.theme.HuangguoTheme

class MainActivity : ComponentActivity() {
    override fun onStart() {
        super.onStart()
        if (!recreatingActivity) {
            val budget = com.huangguo.drama.work.ForegroundTimeBudget.shared
            val serviceType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            }
            budget.onForeground(this, serviceType)
        }
        recreatingActivity = false
    }

    override fun onStop() {
        recreatingActivity = isChangingConfigurations
        super.onStop()
    }

    private var pendingComicLink by mutableStateOf<ComicLink?>(null)
    private var pendingSharedText by mutableStateOf<String?>(null)
    private var pendingExternalUri by mutableStateOf<Uri?>(null)
    private val pendingExternalQueue = java.util.ArrayDeque<Uri>()
    private var pendingSharedTextKey: String? = null
    private var receivingExternalUri: Uri? = null
    private var receiveImportJob: Job? = null
    private var receiveImportGeneration = 0L
    private var sharedTextJob: Job? = null
    private var sharedTextGeneration = 0L
    private val sharedTextStore by lazy { PendingSharedTextStore(cacheDir) }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            // Non-intrusive session check: no blocking fallback UI if denied.
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.light(AndroidColor.TRANSPARENT, AndroidColor.TRANSPARENT)
        )
        requestNotificationPermissionIfNeeded()
        val restoredPendingUri = savedInstanceState?.getString(STATE_PENDING_EXTERNAL_URI)
            ?.takeIf { it.isNotBlank() }
            ?.let { raw -> runCatching { Uri.parse(raw) }.getOrNull() }
        if (restoredPendingUri != null) {
            pendingExternalUri = restoredPendingUri
        }
        savedInstanceState?.getStringArrayList("pending_external_queue")?.mapNotNull {
            runCatching { Uri.parse(it) }.getOrNull()
        }?.let { pendingExternalQueue.addAll(it) }
        val restoredSharedTextKey = savedInstanceState?.getString(STATE_PENDING_SHARED_TEXT_KEY)
        pendingSharedTextKey = restoredSharedTextKey
        val fallbackSharedText = if (savedInstanceState?.getBoolean("pending_shared_text") == true) sharedText(intent) else null
        if (!restoredSharedTextKey.isNullOrBlank()) {
            val restoreGeneration = ++sharedTextGeneration
            sharedTextJob?.cancel()
            sharedTextJob = lifecycleScope.launch {
                val restored = withContext(Dispatchers.IO) {
                    runCatching { sharedTextStore.restore(restoredSharedTextKey) }.getOrNull()
                }
                if (sharedTextGeneration == restoreGeneration && pendingSharedTextKey == restoredSharedTextKey && pendingSharedText == null) {
                    pendingSharedText = restored ?: fallbackSharedText
                }
            }
        } else {
            pendingSharedText = fallbackSharedText
        }
        savedInstanceState?.getString(STATE_RECEIVING_EXTERNAL_URI)?.let { raw ->
            retainExternalUri(Uri.parse(raw))
        }
        pendingComicLink = ComicLink.parse(savedInstanceState?.getString(STATE_COMIC_LINK)?.let(Uri::parse))
        receiveExternalImport(intent, savedInstanceState != null)
        val app = application as HuangguoApp
        setContent {
            HuangguoTheme {
                HuangguoRootApp(
                    repository = app.repository,
                    singleShotAiRewriter = app.singleShotAiRewriter,
                    agentCore = app.novelAgentCore,
                    agentClient = app.novelAgentClient,
                    comicBookStore = app.comicBookStore,
                    comicGenerationPipeline = app.comicGenerationPipeline,
                    agentModelSlotStore = app.agentModelSlotStore,
                    agentSkillStore = app.agentSkillStore,
                    comicLink = pendingComicLink,
                    onComicLinkConsumed = { if (it == pendingComicLink) pendingComicLink = null },
                    pendingExternalUri = pendingExternalUri,
                    pendingSharedText = pendingSharedText,
                    onSharedTextConsumed = {
                        if (pendingSharedText == it) {
                            sharedTextGeneration++
                            sharedTextJob?.cancel()
                            sharedTextJob = null
                            val keyToRemove = pendingSharedTextKey
                            pendingSharedText = null
                            pendingSharedTextKey = null
                            if (!keyToRemove.isNullOrBlank()) {
                                lifecycleScope.launch(Dispatchers.IO) { runCatching { sharedTextStore.remove(keyToRemove) } }
                            }
                            if (pendingExternalUri == null) pendingExternalUri = pendingExternalQueue.pollFirst()
                        }
                    },
                    onExternalUriConsumed = { consumedUri ->
                        val wasCurrent = pendingExternalUri == consumedUri
                        pendingExternalUri = resolvePendingExternalUriAfterConsumed(
                            currentPendingUri = pendingExternalUri,
                            consumedUri = consumedUri
                        )
                        if (wasCurrent) pendingExternalUri = pendingExternalQueue.pollFirst()
                        else pendingExternalQueue.remove(consumedUri)
                    },
                    onRenderingActiveChanged = { rendering ->
                        if (rendering) {
                            window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        } else {
                            window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        }
                    }
                )
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingComicLink?.let { outState.putString(STATE_COMIC_LINK, it.uri().toString()) }
        outState.putStringArrayList("pending_external_queue", ArrayList(pendingExternalQueue.map { it.toString() }))
        receivingExternalUri?.let { outState.putString(STATE_RECEIVING_EXTERNAL_URI, it.toString()) }
        outState.putBoolean("pending_shared_text", pendingSharedText != null)
        pendingSharedTextKey?.let { outState.putString(STATE_PENDING_SHARED_TEXT_KEY, it) }
        pendingExternalUri?.let { uri ->
            outState.putString(STATE_PENDING_EXTERNAL_URI, uri.toString())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveExternalImport(intent, false)
    }

    private fun sharedText(intent: Intent?): String? = extractSharedText(intent)

    private fun retainExternalUri(uri: Uri) {
        val generation = ++receiveImportGeneration
        receiveImportJob?.cancel()
        receivingExternalUri = uri
        receiveImportJob = lifecycleScope.launch {
            try {
                runCatchingCancellable { retainExternalImportUri(this@MainActivity, uri) }
                    .onSuccess {
                        if (receiveImportGeneration == generation) {
                            if (pendingExternalUri == null && pendingSharedText == null) pendingExternalUri = it else if (pendingExternalQueue.size < 50) pendingExternalQueue.addLast(it)
                            else { discardPendingExternalDocument(this@MainActivity, it); Toast.makeText(this@MainActivity, "待审阅文件已达 50 个上限", Toast.LENGTH_LONG).show() }
                        } else discardPendingExternalDocument(this@MainActivity, it)
                    }
                    .onFailure {
                        if (receiveImportGeneration == generation) {
                            Toast.makeText(this@MainActivity, it.message ?: "分享文件暂存失败，请重新选择文件", Toast.LENGTH_LONG).show()
                        }
                    }
            } finally {
                if (receiveImportGeneration == generation) receivingExternalUri = null
            }
        }
    }

    private fun receiveExternalImport(intent: Intent?, restored: Boolean) {
        if (intent?.action == Intent.ACTION_VIEW && intent.data?.scheme == "huangguo") {
            if (!restored) pendingComicLink = ComicLink.parse(intent.data)
            return
        }
        if (intent == null || !shouldProcessExternalImportIntent(intent, restored)) return
        if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
            val uris = extractExternalImportUris(intent)
            if (uris.isEmpty()) {
                Toast.makeText(this, externalImportHint(intent), Toast.LENGTH_LONG).show()
                return
            }
            sharedTextGeneration++
            sharedTextJob?.cancel()
            sharedTextJob = null
            val oldKeyToRemove = pendingSharedTextKey
            pendingSharedTextKey = null
            pendingSharedText = null
            if (!oldKeyToRemove.isNullOrBlank()) {
                lifecycleScope.launch(Dispatchers.IO) { runCatching { sharedTextStore.remove(oldKeyToRemove) } }
            }
            val generation = ++receiveImportGeneration
            receiveImportJob?.cancel()
            receivingExternalUri = null
            receiveImportJob = lifecycleScope.launch {
                var retainedAny = false
                for (uri in uris) {
                    try {
                        val retained = retainExternalImportUri(this@MainActivity, uri)
                        if (generation != receiveImportGeneration) { discardPendingExternalDocument(this@MainActivity, retained); break }
                        if (pendingExternalUri == null && pendingSharedText == null) pendingExternalUri = retained else if (pendingExternalQueue.size < 50) pendingExternalQueue.addLast(retained)
                        else { discardPendingExternalDocument(this@MainActivity, retained); Toast.makeText(this@MainActivity, "待审阅文件已达 50 个上限", Toast.LENGTH_LONG).show(); break }
                        retainedAny = true
                    } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled
                    } catch (error: Exception) {
                        Toast.makeText(this@MainActivity, error.message ?: "分享文件暂存失败", Toast.LENGTH_LONG).show()
                    }
                }
                if (generation == receiveImportGeneration && retainedAny) {
                    markExternalImportIntentConsumed(intent)
                    setIntent(intent)
                }
            }
            return
        }
        val uri = extractExternalImportUri(intent)
        val text = if (uri == null) sharedText(intent) else null
        if (text != null) {
            val generation = ++sharedTextGeneration
            sharedTextJob?.cancel()
            val oldKey = pendingSharedTextKey
            sharedTextJob = lifecycleScope.launch {
                val savedKey = try {
                    withContext(Dispatchers.IO) {
                        val key = sharedTextStore.save(text)
                        sharedTextStore.remove(oldKey)
                        key
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (error: Exception) {
                    if (generation == sharedTextGeneration) {
                        Toast.makeText(this@MainActivity, error.message ?: "分享文本保存失败，请重试", Toast.LENGTH_LONG).show()
                    }
                    return@launch
                }
                if (generation != sharedTextGeneration) {
                    withContext(Dispatchers.IO) { runCatching { sharedTextStore.remove(savedKey) } }
                    return@launch
                }
                pendingSharedTextKey = savedKey
                pendingExternalUri?.let { pendingExternalQueue.addFirst(it) }
                pendingExternalUri = null
                pendingSharedText = text
                markExternalImportIntentConsumed(intent)
                setIntent(intent)
            }
            return
        } else if (uri != null) {
            sharedTextGeneration++
            sharedTextJob?.cancel()
            sharedTextJob = null
            val oldKeyToRemove = pendingSharedTextKey
            pendingSharedTextKey = null
            pendingSharedText = null
            if (!oldKeyToRemove.isNullOrBlank()) {
                lifecycleScope.launch(Dispatchers.IO) { runCatching { sharedTextStore.remove(oldKeyToRemove) } }
            }
            retainExternalUri(uri)
        } else {
            Toast.makeText(this, externalImportHint(intent), Toast.LENGTH_LONG).show()
        }
        markExternalImportIntentConsumed(intent)
        setIntent(intent)
    }

    private fun requestNotificationPermissionIfNeeded() {
        val granted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && shouldRequestNotificationPermission(
                sdkInt = Build.VERSION.SDK_INT,
                isAlreadyGranted = granted,
                alreadyRequestedInSession = notificationPermissionRequestedInSession
            )
        ) {
            notificationPermissionRequestedInSession = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    companion object {
        private var recreatingActivity = false
        private const val STATE_COMIC_LINK = "huangguo.state.COMIC_LINK"
        private const val STATE_RECEIVING_EXTERNAL_URI = "huangguo.state.RECEIVING_EXTERNAL_URI"
        internal const val STATE_PENDING_EXTERNAL_URI = "huangguo.state.PENDING_EXTERNAL_URI"
        internal const val STATE_PENDING_SHARED_TEXT_KEY = "huangguo.state.PENDING_SHARED_TEXT_KEY"
        private var notificationPermissionRequestedInSession = false
    }
}

internal fun resolvePendingExternalUriAfterConsumed(
    currentPendingUri: Uri?,
    consumedUri: Uri
): Uri? = if (currentPendingUri == consumedUri) null else currentPendingUri

internal fun shouldRequestNotificationPermission(
    sdkInt: Int,
    isAlreadyGranted: Boolean,
    alreadyRequestedInSession: Boolean
): Boolean {
    if (sdkInt < Build.VERSION_CODES.TIRAMISU) return false
    if (isAlreadyGranted) return false
    if (alreadyRequestedInSession) return false
    return true
}
