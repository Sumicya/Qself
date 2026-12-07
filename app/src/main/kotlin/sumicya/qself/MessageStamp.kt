// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 消息时间标签的取「格式 + 求值」这一段：全是字符串与 java.time，不碰任何 Android 对象，
 * 单测直接调（`ProtoTest` 里 20 余条断言全部打在这几个函数上）。
 *
 * 判据：本文件不出现 `android.` 与 `View`。一旦有人把视图逻辑塞进来，单测就跑不动了，
 * 所以「无 Android 依赖」本身就是一道防线。
 *
 * 失败语义：格式非法、秒数 <= 0、时间越界一律返回空串，调用方按「没有时间可显示」处理；
 * 取不到 QQ 号或序号时把占位符换成空串，绝不把 `{uin}` 这种原样留给用户看。
 * 边数：五个纯函数（validTimePattern / stampTimePattern / messageStamp / messageTime / cachedTimeFormatter），无副作用。
 */

internal const val TIME_PATTERN = "message_time_pattern"

internal const val TIME_FORMAT_GUIDE =
    "格式码：yyyy/yy 年 · MM/M 月 · dd/d 日 · E 星期 · HH/H 0-23时 · kk/k 1-24时 · hh/h 1-12时 · KK/K 0-11时 · a 上下午 · mm/m 分 · ss/s 秒 · SSS/S 毫秒；文字用单引号包裹。时间部分写完后可接 {uin}（发送者 QQ 号）与 {seq}（本条在会话里的序号），例：HH:mm {uin} #{seq}"

private val INVALID_FORMATTER = Any()
private val timeFormatterCache = java.util.concurrent.ConcurrentHashMap<Pair<String, Locale>, Any>()

private fun cachedTimeFormatter(pattern: String, locale: Locale = Locale.getDefault()): DateTimeFormatter? {
    if (pattern.isEmpty() || pattern.any { it.isISOControl() }) return null
    val key = pattern to locale
    val cached = timeFormatterCache[key]
    if (cached != null) return cached as? DateTimeFormatter
    val fmt = runCatching {
        DateTimeFormatter.ofPattern(pattern, locale).also {
            it.format(Instant.EPOCH.atZone(ZoneId.systemDefault()))
        }
    }.getOrNull()
    if (timeFormatterCache.size > 32) timeFormatterCache.clear()
    timeFormatterCache[key] = fmt ?: INVALID_FORMATTER
    return fmt
}

internal fun validTimePattern(pattern: String): Boolean = cachedTimeFormatter(stampTimePattern(pattern)) != null

/** 时间格式按第一个 `{` 切成两段：前面给 DateTimeFormatter，后面按 `{uin}`／`{seq}` 换成 QQ 号与序号。 */
internal fun stampTimePattern(pattern: String): String = pattern.substringBefore('{')

/** 取不到 QQ 号或序号就换成空串，不把占位符留给用户看。 */
internal fun messageStamp(pattern: String, seconds: Long, uin: Long, seq: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val time = messageTime(seconds, stampTimePattern(pattern), zone)
    if (time.isEmpty()) return ""
    return time + pattern.substring(stampTimePattern(pattern).length)
        .replace("{uin}", if (uin > 0) uin.toString() else "")
        .replace("{seq}", if (seq > 0) seq.toString() else "")
}

internal fun messageTime(seconds: Long, pattern: String, zone: ZoneId = ZoneId.systemDefault()): String =
    if (seconds <= 0) "" else runCatching {
        val formatter = cachedTimeFormatter(pattern) ?: cachedTimeFormatter("HH:mm") ?: return@runCatching ""
        formatter.format(Instant.ofEpochSecond(seconds).atZone(zone))
    }.getOrDefault("")
