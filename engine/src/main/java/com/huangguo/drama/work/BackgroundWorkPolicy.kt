package com.huangguo.drama.work

import androidx.work.Constraints
import androidx.work.NetworkType

/**
 * Legacy network setting retained so old preferences and configuration backups still decode.
 * Production scheduling no longer applies a network constraint.
 */
enum class BackgroundNetworkPolicy(
    val id: String,
    val label: String,
    val networkType: NetworkType
) {
    UNMETERED_ONLY("unmetered", "仅 Wi-Fi（不计费网络）", NetworkType.UNMETERED),
    ANY_CONNECTED("connected", "任意可用网络（含移动数据）", NetworkType.CONNECTED),
    NOT_REQUIRED("none", "不要求网络", NetworkType.NOT_REQUIRED);

    companion object {
        fun fromId(raw: String?): BackgroundNetworkPolicy {
            val normalized = raw?.trim().orEmpty()
            return entries.firstOrNull { it.id == normalized } ?: UNMETERED_ONLY
        }
    }
}

/**
 * Legacy background policy. Its fields remain readable for preference and backup compatibility,
 * but network, charging and battery values never constrain execution.
 */
data class BackgroundWorkPolicy(
    val network: BackgroundNetworkPolicy = BackgroundNetworkPolicy.NOT_REQUIRED,
    val requireCharging: Boolean = false,
    val requireBatteryNotLow: Boolean = false,
    val minBatteryPercent: Int = DEFAULT_MIN_BATTERY_PERCENT
) {

    fun sanitized(): BackgroundWorkPolicy = copy(
        network = BackgroundNetworkPolicy.NOT_REQUIRED,
        requireCharging = false,
        requireBatteryNotLow = false,
        minBatteryPercent = minBatteryPercent.coerceIn(MIN_BATTERY_PERCENT, MAX_BATTERY_PERCENT)
    )

    /** No network, charging or low-battery gate; [ignorePowerLimits] is a legacy no-op. */
    fun toConstraints(ignorePowerLimits: Boolean = false): Constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
        .setRequiresCharging(false)
        .setRequiresBatteryNotLow(false)
        .build()

    /** Local exports retain only the storage-space guard needed to avoid corrupted output. */
    fun toLocalOnlyConstraints(ignorePowerLimits: Boolean = false): Constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
        .setRequiresStorageNotLow(true)
        .setRequiresCharging(false)
        .setRequiresBatteryNotLow(false)
        .build()

    /** Legacy API retained for callers from older integrations; battery level never blocks work. */
    fun isBatteryLevelSafe(level: Int, scale: Int, charging: Boolean): Boolean = true

    companion object {
        const val MIN_BATTERY_PERCENT = 5
        const val MAX_BATTERY_PERCENT = 95
        const val DEFAULT_MIN_BATTERY_PERCENT = 20

        val SAFE_DEFAULT = BackgroundWorkPolicy()
        val LOCAL_ONLY = BackgroundWorkPolicy()
    }
}

/** Device snapshot retained for diagnostics and compatibility with older queue data. */
data class BackgroundDeviceState(
    val isCharging: Boolean = false,
    val batteryPercent: Int = -1,
    val isBatteryLow: Boolean = false,
    val hasNetwork: Boolean = true,
    val isMeteredNetwork: Boolean = false,
    val isNetworkKnown: Boolean = false
) {
    companion object {
        val UNKNOWN = BackgroundDeviceState()
    }
}


/** Device network and power conditions no longer explain or block queue scheduling. */
object QueueWaitingReasonResolver {

    const val REASON_SYSTEM_SCHEDULING = "等待系统调度"

    fun resolveBlockingReasons(
        policy: BackgroundWorkPolicy,
        device: BackgroundDeviceState,
        ignorePowerLimits: Boolean = false
    ): List<String> = emptyList()

    fun resolvePrimaryReason(
        policy: BackgroundWorkPolicy,
        device: BackgroundDeviceState,
        ignorePowerLimits: Boolean = false
    ): String = REASON_SYSTEM_SCHEDULING

}
