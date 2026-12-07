// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import java.util.concurrent.ConcurrentHashMap

/**
 * 从 QQ 的消息对象上取三样东西：消息 id、消息记录（getMsgRecord 的返回值）、是不是自己发的。
 *
 * 为什么单独一个文件：这三件事原来在三个文件里各写了一遍——Chat.kt 一份（msgId）、
 * MessageRun.kt 一份（record/isSelfMsg）、MessageStyle.kt 一份（messageRecord/isSelfItem），
 * 五张反射缓存表各存各的方法（Chat.kt 三张、MessageStyle.kt 两张，MessageRun.kt 借用前者），同一个类被多张表分别缓存就等于同一个查找做多遍；
 * 更糟的是「取记录失败就返回 null」这条语义有三份实现，改一处漏两处。
 *
 * 判据（可复算）：全仓 `getMethod("getMsgRecord")` 与 `getMethod("isSelf")` 各只出现一次，
 * 命令：`grep -rn 'getMethod("getMsgRecord")\|getMethod("isSelf")' app/src/main/kotlin`。
 *
 * 失败语义：任一步反射失败都返回 null / false，调用方按「取不到就不美化」处理，
 * 与三份旧实现逐字一致。
 * 边数：三个入口（msgId / msgRecordOf / isSelfMsgOf）三张表，被 Chat、MessageRun、MessageStyle 三处调用。
 */

private val msgIdGetters = ConcurrentHashMap<Class<*>, java.lang.reflect.Method>()
private val msgRecordGetters = ConcurrentHashMap<Class<*>, java.lang.reflect.Method>()
private val isSelfGetters = ConcurrentHashMap<Class<*>, java.lang.reflect.Method>()

internal fun msgId(item: Any?): Long? = item?.let {
    runCatching {
        val m = msgIdGetters.getOrPut(it.javaClass) { it.javaClass.getMethod("getMsgId") }
        m.invoke(it) as? Long
    }.getOrNull()
}

internal fun msgRecordOf(item: Any?): Any? = item?.let {
    runCatching {
        val m = msgRecordGetters.getOrPut(it.javaClass) { it.javaClass.getMethod("getMsgRecord") }
        m.invoke(it)
    }.getOrNull()
}

internal fun isSelfMsgOf(item: Any?): Boolean = item?.let {
    runCatching {
        val m = isSelfGetters.getOrPut(it.javaClass) { it.javaClass.getMethod("isSelf") }
        m.invoke(it) as? Boolean
    }.getOrNull() == true
} ?: false
