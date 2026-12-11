// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

/** 自由化 + 净化：不要 X5、不要统计、不要崩溃上报、不要红点和会员等级。不存在 require：QQ 改混淆名是常态，一个门找不全不该让别的功能跟着不装。 */

/** X5 内核问「外部是否强制系统 WebView」，答是。 */
fun systemWebView() = cls("com.tencent.smtt.sdk.QbSdk").constant(true) { it.name == "getIsSysWebViewForcedByOuter" }

/**
 * 灯塔 (beacon) 的事件上报与 QQ 自家 StatisticCollector 全部空转。
 * 更正（2026-12-11，主人实测）：旧注释「登录风控不受影响」不成立——空转名单里就有
 * `UserAction.loginEvent` 与 `doUploadRecords`，整条上报通道断掉后 QQ 会被风控踢下线；
 * 「系统WebView」同样致掉线。两项均已改默认关，面板标警示。定位真凶的二分实验（一次只开一项）待真机。
 */
fun noTelemetry() {
    cls("com.tencent.beacon.event.UserAction").apply {
        constant(false) { it.returnType == java.lang.Boolean.TYPE && (it.name.startsWith("on") || it.name == "loginEvent") }
        constant(null) { it.returnType == Void.TYPE && (it.name.startsWith("onPage") || it.name == "doUploadRecords") }
    }
    // 调用方会读返回值，给 errorCode=1 的真对象；返回 null 会让它 NPE。
    val result = cls("com.tencent.beacon.event.open.EventResult").getConstructor(Integer.TYPE, java.lang.Long.TYPE, String::class.java)
    hook(cls("com.tencent.beacon.event.open.BeaconReport").method("report")) { result.newInstance(1, 0L, "") }
    cls("com.tencent.mobileqq.statistics.StatisticCollector")
        .constant(null) { it.returnType == Void.TYPE && (it.name.startsWith("collectPerformance") || it.name.startsWith("report")) }
}

/** RQD/Bugly 不初始化：崩溃就按系统的来，不往腾讯传栈。 */
fun noCrashReport() = cls("com.tencent.feedback.eup.CrashReport").constant(null) { it.name.startsWith("initCrashReport") && it.returnType == Void.TYPE }

/**
 * 把一批「类名 → 方法名」的门方法钉成固定返回值。
 *
 * 每个名字单独找、单独报：一个类改包不影响其他类，一个方法改名不影响同类里的其他方法。
 * 返回实际挂上的方法数，调用方据此决定要不要报错——单个没命中不抛，全都没命中才算这个功能装失败。
 */
private fun gates(value: Any?, vararg specs: Pair<String, List<String>>) {
    for ((className, names) in specs) {
        val type = runCatching { cls(className) }.getOrNull() ?: run { log("整类缺失：$className"); continue }
        for (name in names) {
            // 就近就取：子类 override 就停子类，只挂这一层全部重载（和 hookAll 同一套语义）。
            val found = generateSequence<Class<*>>(type) { it.superclass }
                .firstNotNullOfOrNull { c -> c.declaredMethods.filter { it.name == name && it.returnType == java.lang.Boolean.TYPE }.takeIf { ms -> ms.isNotEmpty() } }
                .orEmpty()
            if (found.isEmpty()) log("门方法未命中：$className#$name") else found.forEach { hook(it.apply { isAccessible = true }) { value } }
        }
    }
}

/** 群、资料卡、游戏中心、乐吧、虚拟形象的红点和引导气泡：门方法一律答「不显示」。 */
fun noRedDot() = gates(false,
    "com.tencent.mobileqq.troop.utils.api.impl.TroopUtilsApiImpl" to
        listOf("isShowRedPoint", "isShowKingTeamRedPoint", "isTroopTagNeedRedDot"),
    "com.tencent.mobileqq.gamecenter.api.impl.GameCenterRedPointConfigApiImpl" to
        listOf("canShowSpecialRedPoint", "isJumpByRedPoint"),
    "com.tencent.mobileqq.minigame.api.impl.MiniGameMetaGuideBubbleApiImpl" to
        listOf("shouldShowLebaGuideBubble", "hasGuideBubbleRedTouch"),
    "com.tencent.mobileqq.profilecard.api.impl.ProfileCardApiImpl" to
        listOf("showProfileRedPointGuide", "showProfileZplanUserGuide"),
    "com.tencent.mobileqq.zplan.aio.impl.ZPlanBadgeManagerImpl" to
        listOf("isEntranceShow", "canShowTips"),
)

/** 资料卡上的会员等级图标：SVIP / VIP / 大会员 / 大会员年费一律判成不是。 */
fun plainCard() = gates(false,
    "com.tencent.mobileqq.profilecard.component.content.ElegantProfileAccountLevelComponent" to
        listOf("isSuperVip", "isQQVip", "isBigClubVip", "isBigClubYearVip"),
)
