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
import com.huangguo.drama.ui.theme.HuangguoTheme

class MainActivity : ComponentActivity() {
    override fun onStart() {
        super.onStart()
        if (android.os.Build.VERSION.SDK_INT >= 35 && !recreatingActivity) {
            val budget = com.huangguo.drama.work.ForegroundTimeBudget.shared
            budget.onForeground(this, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }
        recreatingActivity = false
    }

    override fun onStop() {
        recreatingActivity = isChangingConfigurations
        super.onStop()
    }

    private var pendingSharedText by mutableStateOf<String?>(null)
    private var pendingExternalUri by mutableStateOf<Uri?>(null)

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
        if (savedInstanceState?.getBoolean("pending_shared_text") == true) pendingSharedText = sharedText(intent)
        receiveExternalImport(intent, savedInstanceState != null)
        val app = application as HuangguoApp
        setContent {
            HuangguoTheme {
                HuangguoRootApp(
                    repository = app.repository,
                    agentCore = app.novelAgentCore,
                    agentClient = app.novelAgentClient,
                    comicBookStore = app.comicBookStore,
                    comicGenerationPipeline = app.comicGenerationPipeline,
                    agentModelSlotStore = app.agentModelSlotStore,
                    agentSkillStore = app.agentSkillStore,
                    pendingExternalUri = pendingExternalUri,
                    pendingSharedText = pendingSharedText,
                    onSharedTextConsumed = { if (pendingSharedText == it) pendingSharedText = null },
                    onExternalUriConsumed = { consumedUri ->
                        pendingExternalUri = resolvePendingExternalUriAfterConsumed(
                            currentPendingUri = pendingExternalUri,
                            consumedUri = consumedUri
                        )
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
        outState.putBoolean("pending_shared_text", pendingSharedText != null)
        pendingExternalUri?.let { uri ->
            outState.putString(STATE_PENDING_EXTERNAL_URI, uri.toString())
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        receiveExternalImport(intent, false)
    }

    private fun sharedText(intent: Intent?): String? {
        if (intent?.action != Intent.ACTION_SEND || intent.type?.startsWith("text/") != true) return null
        return runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() }
            .getOrNull()?.takeIf { it.isNotBlank() }
    }

    private fun receiveExternalImport(intent: Intent?, restored: Boolean) {
        if (intent == null || !shouldProcessExternalImportIntent(intent, restored)) return
        val uri = extractExternalImportUri(intent)
        val text = if (uri == null) sharedText(intent) else null
        if (text != null) {
            pendingExternalUri = null
            pendingSharedText = text
        } else if (uri != null) {
            pendingSharedText = null
            runCatching {
                contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            pendingExternalUri = uri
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
        internal const val STATE_PENDING_EXTERNAL_URI = "huangguo.state.PENDING_EXTERNAL_URI"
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
