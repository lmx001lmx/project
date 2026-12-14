package com.huangguo.drama.work

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import androidx.work.Constraints
import androidx.work.NetworkType

/**
 * 后台制片任务的网络约束档位。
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
 * 后台制片任务的运行约束策略。
 *
 * 默认保持「仅 Wi-Fi + 充电中 + 电量不低 + 20% 运行期电量护栏」的安全口径，
 * 用户可在「模型与我」中按需放宽；「忽略充电限制立即运行」只放开充电与电量约束，
 * 网络策略始终生效，避免在移动数据下意外产生云端费用。
 */
data class BackgroundWorkPolicy(
    val network: BackgroundNetworkPolicy = BackgroundNetworkPolicy.UNMETERED_ONLY,
    val requireCharging: Boolean = true,
    val requireBatteryNotLow: Boolean = true,
    val minBatteryPercent: Int = DEFAULT_MIN_BATTERY_PERCENT
) {

    fun sanitized(): BackgroundWorkPolicy = copy(
        minBatteryPercent = minBatteryPercent.coerceIn(MIN_BATTERY_PERCENT, MAX_BATTERY_PERCENT)
    )

    /** 生成 WorkManager 约束；[ignorePowerLimits] 为 true 时放开充电与电量要求。 */
    fun toConstraints(ignorePowerLimits: Boolean = false): Constraints = Constraints.Builder()
        .setRequiredNetworkType(network.networkType)
        .setRequiresCharging(requireCharging && !ignorePowerLimits)
        .setRequiresBatteryNotLow(requireBatteryNotLow && !ignorePowerLimits)
        .build()

    /**
     * 生成纯本地任务（如本地 MP4 长片合片）的 WorkManager 约束：
     * 强制不要求网络（[NetworkType.NOT_REQUIRED]）并要求存储空间充足（[Constraints.Builder.setRequiresStorageNotLow]），
     * 避免离线状态下长片拼接卡在等待 Wi-Fi。
     */
    fun toLocalOnlyConstraints(ignorePowerLimits: Boolean = false): Constraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
        .setRequiresStorageNotLow(true)
        .setRequiresCharging(requireCharging && !ignorePowerLimits)
        .setRequiresBatteryNotLow(requireBatteryNotLow && !ignorePowerLimits)
        .build()

    /** 运行期电量护栏：充电中或电量达到阈值即放行；遥测缺失时安全放行。 */
    fun isBatteryLevelSafe(level: Int, scale: Int, charging: Boolean): Boolean {
        if (level < 0 || scale <= 0) return true
        if (charging) return true
        return level.toFloat() / scale.toFloat() * 100f >= minBatteryPercent.toFloat()
    }

    companion object {
        const val MIN_BATTERY_PERCENT = 5
        const val MAX_BATTERY_PERCENT = 95
        const val DEFAULT_MIN_BATTERY_PERCENT = 20

        val SAFE_DEFAULT = BackgroundWorkPolicy()
        val LOCAL_ONLY = BackgroundWorkPolicy(
            network = BackgroundNetworkPolicy.NOT_REQUIRED,
            requireCharging = false,
            requireBatteryNotLow = false
        )
    }
}

/**
 * 设备当前状态快照，用于解释「排队等待中」的具体原因。
 */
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

object BackgroundDeviceProbe {

    fun read(context: Context): BackgroundDeviceState {
        val battery = readBattery(context)
        val network = readNetwork(context)
        return BackgroundDeviceState(
            isCharging = battery.first,
            batteryPercent = battery.second,
            isBatteryLow = battery.third,
            hasNetwork = network.first,
            isMeteredNetwork = network.second,
            isNetworkKnown = network.third
        )
    }

    private fun readBattery(context: Context): Triple<Boolean, Int, Boolean> {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return Triple(false, -1, false)
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL ||
            intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
        val percent = if (level >= 0 && scale > 0) {
            ((level.toFloat() / scale.toFloat()) * 100f).toInt().coerceIn(0, 100)
        } else {
            -1
        }
        val low = (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.P &&
            intent.getBooleanExtra(BatteryManager.EXTRA_BATTERY_LOW, false)) ||
            (percent in 0 until 15)
        return Triple(charging, percent, low)
    }

    private fun readNetwork(context: Context): Triple<Boolean, Boolean, Boolean> {
        val manager = runCatching {
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        }.getOrNull() ?: return Triple(true, false, false)
        return runCatching {
            val active = manager.activeNetwork ?: return@runCatching Triple(false, false, true)
            val capabilities = manager.getNetworkCapabilities(active)
                ?: return@runCatching Triple(false, false, true)
            val connected = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            val metered = manager.isActiveNetworkMetered ||
                !capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
            Triple(connected, metered, true)
        }.getOrDefault(Triple(true, false, false))
    }
}

/**
 * 解析排队任务的等待原因：把 WorkManager 的「排队等待中」拆成用户可行动的具体阻塞点。
 */
object QueueWaitingReasonResolver {

    const val REASON_SYSTEM_SCHEDULING = "等待系统调度"

    fun resolveBlockingReasons(
        policy: BackgroundWorkPolicy,
        device: BackgroundDeviceState,
        ignorePowerLimits: Boolean = false
    ): List<String> {
        val safePolicy = policy.sanitized()
        val reasons = mutableListOf<String>()

        if (!ignorePowerLimits) {
            if (safePolicy.requireCharging && !device.isCharging) {
                reasons += "等待充电（后台策略要求充电中）"
            }
            if (safePolicy.requireBatteryNotLow && device.isBatteryLow) {
                reasons += "等待电量恢复（系统判定电量过低）"
            }
            if (!device.isCharging && device.batteryPercent in 0 until safePolicy.minBatteryPercent) {
                reasons += "等待电量 ≥ ${safePolicy.minBatteryPercent}%（当前 ${device.batteryPercent}%）"
            }
        }

        if (device.isNetworkKnown) {
            when (safePolicy.network) {
                BackgroundNetworkPolicy.UNMETERED_ONLY -> {
                    if (!device.hasNetwork) {
                        reasons += "等待网络连接"
                    } else if (device.isMeteredNetwork) {
                        reasons += "等待 Wi-Fi（当前为计费网络）"
                    }
                }
                BackgroundNetworkPolicy.ANY_CONNECTED -> {
                    if (!device.hasNetwork) {
                        reasons += "等待网络连接"
                    }
                }
                BackgroundNetworkPolicy.NOT_REQUIRED -> Unit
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

    /** 是否存在「可通过忽略充电/电量限制」解除的阻塞。 */
    fun canRunNowByIgnoringPowerLimits(
        policy: BackgroundWorkPolicy,
        device: BackgroundDeviceState
    ): Boolean {
        val powerReasons = resolveBlockingReasons(policy, device, ignorePowerLimits = false)
            .filter { it.startsWith("等待充电") || it.startsWith("等待电量") }
        return powerReasons.isNotEmpty()
    }
}
