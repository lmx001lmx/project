package com.huangguo.drama.ui.models

import com.huangguo.drama.data.DiagnosticBundleResult
import com.huangguo.drama.data.OrphanedStorageCleanupResult
import com.huangguo.drama.data.OrphanedStorageReport

data class Wave8EncryptedBackupUiState(
    val isExporting: Boolean = false,
    val isImporting: Boolean = false,
    val statusMessage: String? = null,
    val isError: Boolean = false,
    val lastExportFileName: String? = null
)

data class Wave8StorageAndDiagnosticsUiState(
    val isScanningStorage: Boolean = false,
    val isCleaningStorage: Boolean = false,
    val storageReport: OrphanedStorageReport? = null,
    val lastCleanupResult: OrphanedStorageCleanupResult? = null,
    val isExportingDiagnostics: Boolean = false,
    val lastDiagnosticResult: DiagnosticBundleResult? = null,
    val statusMessage: String? = null,
    val isError: Boolean = false
)
