package com.huangguo.drama.media

import android.os.StatFs
import java.io.File
import java.io.IOException
import java.util.Locale

/**
 * 磁盘可用空间预检守卫。
 *
 * 在成片混剪、跨画幅重构图、分镜合片及缓存拷贝等大文件写盘前校验可用空间，
 * 避免写到一半触发 ENOSPC 导致产物损坏。
 */
object StorageSpaceGuard {

    const val DEFAULT_RESERVE_BYTES: Long = 200L * 1024L * 1024L
    private const val BYTES_PER_MB: Double = 1024.0 * 1024.0

    /**
     * 单元测试可注入的可用字节数探测钩子；生产环境为 `null`，走 [StatFs]。
     */
    @Volatile
    var availableBytesProvider: ((File) -> Long)? = null

    /**
     * 查询 [targetDir] 所在挂载分区的可用字节数。
     * 若目标目录尚未创建，则向上回溯至最近存在的父目录后再使用 [StatFs] 探测。
     */
    fun getAvailableBytes(targetDir: File): Long {
        val probeDir = resolveExistingDirectory(targetDir)
        availableBytesProvider?.let { provider ->
            return provider(probeDir).coerceAtLeast(0L)
        }
        val statBytes = runCatching {
            StatFs(probeDir.absolutePath).availableBytes.coerceAtLeast(0L)
        }.getOrDefault(0L)
        if (statBytes > 0L) return statBytes
        return runCatching { probeDir.usableSpace.coerceAtLeast(0L) }.getOrDefault(0L)
    }

    /**
     * 校验 [targetDir] 所在分区是否满足 `requiredBytes + reserveBytes` 的可用空间要求。
     *
     * @return 充足时返回 `Result.success(availableBytes)`；不足时返回带清晰中文提示（含所需 MB 与当前剩余 MB）的失败结果。
     */
    fun requireAvailableBytes(
        targetDir: File,
        requiredBytes: Long,
        reserveBytes: Long = DEFAULT_RESERVE_BYTES
    ): Result<Long> {
        val safeRequired = requiredBytes.coerceAtLeast(0L)
        val safeReserve = reserveBytes.coerceAtLeast(0L)
        val totalNeeded = if (Long.MAX_VALUE - safeRequired < safeReserve) {
            Long.MAX_VALUE
        } else {
            safeRequired + safeReserve
        }

        val available = getAvailableBytes(targetDir)
        if (available >= totalNeeded) {
            return Result.success(available)
        }

        val neededMb = formatMb(totalNeeded)
        val availableMb = formatMb(available)
        val reserveMb = formatMb(safeReserve)
        val message = "存储空间不足：本次导出需约 $neededMb MB（含 $reserveMb MB 安全预留），" +
            "当前剩余 $availableMb MB，请清理设备存储空间后重试"
        return Result.failure(IOException(message))
    }

    internal fun estimateRequiredBytes(
        inputFiles: Collection<File>,
        multiplier: Double = 1.5,
        minBytes: Long = 32L * 1024L * 1024L
    ): Long {
        val safeMultiplier = multiplier.coerceAtLeast(1.0)
        val totalInputBytes = inputFiles.fold(0L) { acc, file ->
            val len = if (file.exists() && file.isFile) file.length().coerceAtLeast(0L) else 0L
            if (Long.MAX_VALUE - acc < len) Long.MAX_VALUE else acc + len
        }
        val scaled = (totalInputBytes.toDouble() * safeMultiplier).toLong().coerceAtLeast(0L)
        return maxOf(scaled, minBytes.coerceAtLeast(0L))
    }

    fun resolveExistingDirectory(targetDir: File): File {
        val absoluteTarget = targetDir.absoluteFile
        var current: File? = if (absoluteTarget.isFile) {
            absoluteTarget.parentFile
        } else {
            absoluteTarget
        }
        while (current != null && !current.exists()) {
            current = current.parentFile
        }
        return current ?: absoluteTarget
    }

    private fun formatMb(bytes: Long): String {
        val mb = bytes.coerceAtLeast(0L).toDouble() / BYTES_PER_MB
        return String.format(Locale.US, "%.1f", mb)
    }
}
