package com.huangguo.drama.work

import androidx.work.Constraints
import androidx.work.NetworkType

/**
 * Network requirement for background generation work.
 * [fromId] keeps decoding stored preference ids, defaulting to unmetered-only.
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
 * Constraints applied to background generation work.
 * [ignorePowerLimits] drops charging and battery gates while keeping the network requirement.
 */
data class BackgroundWorkPolicy(
    val network: BackgroundNetworkPolicy = BackgroundNetworkPolicy.NOT_REQUIRED,
    val requireCharging: Boolean = false,
    val requireBatteryNotLow: Boolean = false,
    val minBatteryPercent: Int = DEFAULT_MIN_BATTERY_PERCENT
) {

    fun sanitized(): BackgroundWorkPolicy = copy(
        minBatteryPercent = minBatteryPercent.coerceIn(MIN_BATTERY_PERCENT, MAX_BATTERY_PERCENT)
    )

    /** Network requirement is always honored; [ignorePowerLimits] drops charging and battery gates. */
    fun toConstraints(ignorePowerLimits: Boolean = false): Constraints {
        val safe = sanitized()
        return Constraints.Builder()
            .setRequiredNetworkType(safe.network.networkType)
            .setRequiresCharging(!ignorePowerLimits && safe.requireCharging)
            .setRequiresBatteryNotLow(!ignorePowerLimits && safe.requireBatteryNotLow)
            .build()
    }

    /** Local exports need no network but keep the storage-space guard and configured power gates. */
    fun toLocalOnlyConstraints(ignorePowerLimits: Boolean = false): Constraints {
        val safe = sanitized()
        return Constraints.Builder()
            .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
            .setRequiresStorageNotLow(true)
            .setRequiresCharging(!ignorePowerLimits && safe.requireCharging)
            .setRequiresBatteryNotLow(!ignorePowerLimits && safe.requireBatteryNotLow)
            .build()
    }

    /**
     * Charging always counts as safe. Unknown battery readings never block work.
     * When [requireBatteryNotLow] is set, the battery percentage must reach [minBatteryPercent].
     */
    fun isBatteryLevelSafe(level: Int, scale: Int, charging: Boolean): Boolean {
        if (charging) return true
        if (requireCharging) return false
        if (level < 0 || scale <= 0) return true
        if (!requireBatteryNotLow) return true
        val percent = ((level.toLong() * 100L) / scale.toLong()).toInt()
        return percent >= sanitized().minBatteryPercent
    }

    companion object {
        const val MIN_BATTERY_PERCENT = 5
        const val MAX_BATTERY_PERCENT = 95
        const val DEFAULT_MIN_BATTERY_PERCENT = 20

        val SAFE_DEFAULT = BackgroundWorkPolicy()
        val LOCAL_ONLY = BackgroundWorkPolicy()
    }
}

/** Device snapshot used to explain why queued work is waiting for constraints. */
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


/** Explains which configured constraints currently block a queued task. */
object QueueWaitingReasonResolver {

    const val REASON_SYSTEM_SCHEDULING = "等待系统调度"
    const val REASON_WAITING_UNMETERED = "等待 Wi-Fi（不计费网络）"
    const val REASON_WAITING_NETWORK = "等待网络连接"
    const val REASON_WAITING_CHARGING = "等待连接充电器"

    fun resolveBlockingReasons(
        policy: BackgroundWorkPolicy,
        device: BackgroundDeviceState,
        ignorePowerLimits: Boolean = false
    ): List<String> {
        val safe = policy.sanitized()
        val reasons = mutableListOf<String>()
        if (device.isNetworkKnown) {
            when (safe.network) {
                BackgroundNetworkPolicy.UNMETERED_ONLY -> {
                    if (!device.hasNetwork || device.isMeteredNetwork) {
                        reasons += REASON_WAITING_UNMETERED
                    }
                }
                BackgroundNetworkPolicy.ANY_CONNECTED -> {
                    if (!device.hasNetwork) reasons += REASON_WAITING_NETWORK
                }
                BackgroundNetworkPolicy.NOT_REQUIRED -> Unit
            }
        }
        val powerStateKnown = device.isCharging || device.batteryPercent >= 0 || device.isBatteryLow
        if (!ignorePowerLimits && powerStateKnown) {
            when {
                safe.requireCharging && !device.isCharging -> reasons += REASON_WAITING_CHARGING
                !device.isCharging && safe.requireBatteryNotLow && (
                    (device.batteryPercent >= 0 && device.batteryPercent < safe.minBatteryPercent) ||
                        (device.batteryPercent < 0 && device.isBatteryLow)
                    ) -> reasons += "等待电量充足（至少 ${safe.minBatteryPercent}%）"
            }
        }
        return reasons
    }

    fun resolvePrimaryReason(
        policy: BackgroundWorkPolicy,
        device: BackgroundDeviceState,
        ignorePowerLimits: Boolean = false
    ): String = resolveBlockingReasons(policy, device, ignorePowerLimits).firstOrNull()
        ?: REASON_SYSTEM_SCHEDULING

}
