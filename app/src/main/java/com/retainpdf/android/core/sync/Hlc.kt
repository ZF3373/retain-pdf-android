package com.retainpdf.android.core.sync

import java.util.Locale

/**
 * 混合逻辑时钟:`<毫秒 13 位>-<计数 6 位>-<设备号>`,字符串比较即先后。
 * 与电脑版 sync/clock.rs 一致。
 */
class Hlc(var ms: Long = 0, var counter: Long = 0) {
    // 格式 7 以字符串比较时钟，各设备必须使用相同的 ASCII 数字。
    fun encode(): String = "%013d-%06d".format(Locale.ROOT, ms, counter)

    fun tick(physicalMs: Long, device: String): String {
        if (physicalMs > ms) {
            ms = physicalMs
            counter = 0
        } else {
            counter += 1
        }
        return "${encode()}-$device"
    }

    fun observe(clock: String) {
        val seen = parse(clock) ?: return
        if (seen.first > ms || (seen.first == ms && seen.second > counter)) {
            ms = seen.first
            counter = seen.second
        }
    }

    companion object {
        fun parse(text: String): Pair<Long, Long>? {
            val parts = text.split('-')
            if (parts.size < 2) return null
            val ms = parts[0].toLongOrNull() ?: return null
            val counter = parts[1].toLongOrNull() ?: return null
            return ms to counter
        }

        fun fromEncoded(text: String?): Hlc {
            val parsed = text?.let { parse(it) } ?: return Hlc()
            return Hlc(parsed.first, parsed.second)
        }

        fun nowMs(): Long = System.currentTimeMillis()

        /** ISO 时间 -> 毫秒;解析不了用现在。 */
        fun isoMs(text: String): Long = try {
            java.time.Instant.parse(text).toEpochMilli().coerceAtLeast(0)
        } catch (e: Exception) {
            try {
                java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli().coerceAtLeast(0)
            } catch (e2: Exception) {
                nowMs()
            }
        }
    }
}
