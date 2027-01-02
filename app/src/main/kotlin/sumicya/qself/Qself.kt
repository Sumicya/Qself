// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.HotReloadedParam
import io.github.libxposed.api.XposedModuleInterface.HotReloadingParam
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam

/** 这版 QQ 里没装上的功能。开关面板给它们画 ✗，点击显示失败原因，不伪装成可启用。 */
val failed = mutableSetOf<String>()
val failures = mutableMapOf<String, String>()

/**
 * 功能清单：名字（也是开关的键）、是否只在主进程、一句描述、装法。开关面板按这个顺序排。
 * 装法找不到类就抛，install 接住写进日志，不连累别的；装法是 {} 的是 Looks.kt 里按名字查开关的视图规则。
 */
class Feature(val name: String, val main: Boolean, val desc: String, val install: () -> Any?, val default: Boolean = true)

val features = listOf(
    Feature("玻璃底栏", true, "底栏浮成一颗玻璃胶囊", {}),
    Feature("壁纸取色", true, "模块配色使用系统壁纸角色色；关闭后用默认配色", {}),
    Feature("隐藏频道动态", true, "底栏藏掉频道/动态/小世界", {}),
    Feature("输入栏药丸", true, "原生输入框与发送按钮独立药丸化，保留全部按钮", ::inputLayout),
    Feature("输入区按导航栏留白", true, "快捷栏显示时输入区仍按导航栏留白；关掉则随 QQ 原始内边距（快捷栏没显示时两种一样）", {}),
    Feature("侧栏精简", true, "藏一起听/一起看和侧栏会员那排", ::drawerMenu),
    Feature("气泡统一", true, "充值/个性气泡底图归零，统一玻璃底板", ::plainBubble),
    Feature("字体统一", true, "魔法字体归零", ::plainFont),
    Feature("隐藏头像挂件", true, "消息头像不画挂件", ::noPendant),
    Feature("防撤回", true, "撤回的消息留下，插灰字", ::antiRecall),
    Feature("消息时间", true, "气泡内底部绘制自定义格式时间，适配全部消息类型", ::messageTimestamps),
    Feature("头像圆角", true, "聊天头像圆角比例可调，关闭恢复原样", ::customAvatarCorners),
    Feature("At可点", true, "点按群消息中的 @名字 打开对应资料卡", ::clickableMentions),
    Feature("连发合并", true, "他人左对齐、自己右对齐、灰字居中；昵称只留组首、续条收紧间距，头像不合并", ::groupRuns),
    Feature("双击回应", true, "双击消息直接贴上快捷回应表情，不弹全屏文字预览", ::doubleTapReaction),
    Feature("语音倍速", true, "记住语音播放倍速且不被单条播完重置，波形条支持直接拖动", ::pttSpeedMemory),
    Feature("回复不@", true, "回复不往输入框插 @昵称", ::replyNoAt),
    Feature("转发多选", true, "转发页常显多选入口", ::multiForward),
    Feature("转发不限人数", true, "转发选人不再卡 9 个", ::noForwardLimit),
    Feature("左滑回复", true, "卡片消息也能左滑回复", ::replyAnyMsg),
    Feature("隐藏在线状态", true, "昵称下那行在线状态藏掉", {}),
    Feature("未读实数", true, "角标不再停在 99+", ::exactCount),
    Feature("+面板精简", true, "+ 面板只留正经附件", ::plusPanel),
    Feature("隐藏红点引导", true, "红点和引导气泡不亮", ::noRedDot),
    Feature("隐藏会员等级", true, "资料卡不画 SVIP/VIP 图标", ::plainCard),
    Feature("停止轻互动", true, "轻互动特效不播", ::noLightInteraction),
    Feature("停止表情雨", true, "表情雨不下", ::noEmojiRain),
    Feature("页面过渡动效", true, "页签、会话、群聊切页时整页展开一次，关掉就直出", {}),
    Feature("通知现代化", true, "QQ 消息通知换成大文本样式，长消息在锁屏上不再只剩半句", ::modernNotifications),
    Feature("系统WebView", false, "网页走系统 WebView，不加载 X5（实测会致 QQ 被踢下线，建议保持关闭）", ::systemWebView, default = false),
    Feature("停止统计上报", false, "灯塔统计空转（实测会致 QQ 被踢下线，建议保持关闭）", ::noTelemetry, default = false),
    Feature("停止崩溃上报", false, "不初始化 Bugly", ::noCrashReport),
    Feature("全量日志", false, "录制 QQ 全量 QLog、钩子轨迹与界面树快照，支持一键导出/复制", ::fullQqLogger),
)

val featureDefaults = features.associate { it.name to it.default }

/** 菜单与日志的分组：从外到内排（底栏 → 输入 → 消息 → 账号 → 杂项 → 系统），名字一律说清「开了会怎样」。 */
val featureGroups = listOf(
    "底栏与导航" to listOf("玻璃底栏", "壁纸取色", "隐藏频道动态", "未读实数", "隐藏红点引导"),
    "输入与面板" to listOf("输入栏药丸", "输入区按导航栏留白", "+面板精简", "侧栏精简"),
    "消息" to listOf("连发合并", "消息时间", "气泡统一", "字体统一", "头像圆角", "隐藏头像挂件", "防撤回",
        "At可点", "双击回应", "语音倍速", "回复不@", "左滑回复"),
    "转发与账号" to listOf("转发多选", "转发不限人数", "隐藏在线状态", "隐藏会员等级"),
    "特效与上报" to listOf("停止轻互动", "停止表情雨", "页面过渡动效", "停止统计上报", "停止崩溃上报"),
    "系统与诊断" to listOf("通知现代化", "系统WebView", "全量日志"),
)

/** 按分组顺序摊平；漏进分组表的开关归到「其他」，绝不在菜单里凭空消失。 */
fun featuresByGroup(): List<Pair<String, List<Feature>>> {
    val byName = features.associateBy { it.name }
    val grouped = featureGroups.map { (g, names) -> g to names.mapNotNull { byName[it] } }
    val used = featureGroups.flatMap { it.second }.toSet()
    val rest = features.filter { it.name !in used }
    return if (rest.isEmpty()) grouped else grouped + ("其他" to rest)
}

/** 分组表与功能表对不上的地方，安装时直接报出来，不靠肉眼核对。 */
fun featureGroupGaps(): List<String> {
    val all = features.map { it.name }
    val grouped = featureGroups.flatMap { it.second }
    return (all - grouped.toSet()).map { "开关没进任何分组：$it" } +
        (grouped.toSet() - all.toSet()).map { "分组里有不存在的开关：$it" } +
        grouped.groupBy { it }.filter { it.value.size > 1 }.keys.map { "开关被分进多个组：$it" }
}

/**
 * libxposed 入口。功能默认开启（「系统WebView」「停止统计上报」两项默认关：开着实测被风控踢下线）；
 * 配置入口在 QQ 主页独立设置短胶囊中，实际生效受对象生命周期限制。
 * 三条进入路径（首次加载 / 热重载接棒 / 热重载重装）都收敛到 [install]，只在那里写两个全局句柄。
 */
class Qself : XposedModule() {
    private var process = ""
    private var installed: ClassLoader? = null

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        process = param.processName
    }

    /**
     * 每个进程各装各的：`isFirstPackage` 只对第一个报到的进程为真，
     * 用它当门会让后起的进程一个钩子都没有（而日志里又只有第一行 install，看上去正常）。
     * 主进程与非主进程装的功能本来就按 Feature.main 分过，这里不需要再挡。
     */
    override fun onPackageLoaded(param: PackageLoadedParam) {
        // 进程名只有 ModuleLoadedParam 给；这里沿用 onModuleLoaded 存下的那个。
        install(param.defaultClassLoader)
    }

    /** 换 APK 时 LSPosed 热重载：旧的一代把 ClassLoader 传给新的一代，新的一代重装。 */
    override fun onHotReloading(param: HotReloadingParam): Boolean {
        if (!restoreUi()) return false
        param.setSavedInstanceState(installed)
        return true
    }

    override fun onHotReloaded(param: HotReloadedParam) {
        // 旧钩子必须全部卸干净才装新代，否则同一方法上挂两套拦截器。
        // 这里不能用 xposed.log：新一代的 onHotReloaded 可能早于 install() 跑，xposed 还没赋值，
        // 直接访问会抛 UninitializedPropertyAccessException —— 报错路径自己先崩。log() 里各自兜住。
        val stuck = param.oldHookHandles.mapNotNull { handle -> runCatching { handle.unhook() }.exceptionOrNull() }
        if (stuck.isNotEmpty()) {
            log("旧钩子卸载失败 ${stuck.size} 个；停止新代安装，请强行停止 QQ 后再打开", stuck.first())
            return
        }
        process = param.processName
        (param.savedInstanceState as? ClassLoader)?.let(::install)
    }

    private fun install(classLoader: ClassLoader) {
        xposed = this
        loader = classLoader
        installed = classLoader
        installAll(process, classLoader)
    }
}

/** 模块服务的宿主。作用域配错时模块会被注入到别的 App，这类进程一律不装。 */
internal const val HOST_PACKAGE = "com.tencent.mobileqq"

/** 这个进程是不是宿主自己的（含内测包、渠道包这类前缀相同的包名）。 */
internal fun isOurHost(name: String): Boolean = name.startsWith(HOST_PACKAGE)

/**
 * 主进程判据：属于宿主，且包名不带冒号（子进程一律是 `包名:xxx`）。
 *
 * 原来写死「等于 com.tencent.mobileqq」。那个写法在两种情况下会把主进程功能整批跳过：
 * 一是宿主换了包名（内测包、渠道包、分身），二是这个判据被用在别的进程名上。
 * 两者都表现为「模块好像没生效」，而且跳过是静默的，日志里看不出来。
 */
internal fun isMainProcess(name: String): Boolean = isOurHost(name) && !name.contains(':')

/** 装全部功能。每项单独 try，一项失败只记进 [failed]，不连累后面的。 */
internal fun installAll(processName: String, classLoader: ClassLoader, main: Boolean = isMainProcess(processName)) {
    // 装之前先记一行：真机上「模块没生效」与「生效了但某项装失败」在界面上长得一样，
    // 这一行是唯一的区分点（进程名 + 主/子）。
    runCatching { recordQselfEvent("install 进程=$processName 主进程=$main") }
    failed.clear(); failures.clear()
    val report = StringBuilder("init ${moduleVersion()}")
    for (f in features) if (!f.main || main) report.append(installOne(f))
    feature = null // 视图扫描不归任何开关管，自带名字
    if (main) runCatching { installFeature(null, ::looks) }.onFailure { log("视图扫描安装失败", it) }
    frameEventSink = ::recordQselfEvent
    runCatching { FrameMeter.install() }.onFailure { log("帧率采样安装失败", it) }
    runCatching { stallWatch() }.onFailure { log("主线程计时安装失败", it) }
    log(report.toString()); featureGroupGaps().forEach { log(it) }
}

/** 顶层函数（非 Qself 私有方法）为的是能在 JVM 上直接测它。 */
internal fun installOne(feature: Feature): String = StringBuilder().apply {
    runCatching { installFeature(feature.name, feature.install) }
        .onSuccess { append(" ✓").append(feature.name) }
        .onFailure {
            failed += feature.name
            failures[feature.name] = it.stackTraceToString()
            append(" ✗").append(feature.name).append('(').append(it.toString().take(120)).append(')')
            log("安装失败：${feature.name}；本项钩子已尝试回滚", it)
        }
}.toString()

/** 热重载先还原旧代视图与监听器，防止两代布局、动画同时操纵同一窗口。 */
private fun restoreUi(): Boolean {
    val finished = java.util.concurrent.CountDownLatch(1)
    var failure: Throwable? = null
    val restore = Runnable {
        try {
            resetMessageStyle(); resetChatLayout(); resetInputLayout(); resetLooks(); resetMenus()
        } catch (t: Throwable) { failure = t }
        finally {
            runCatching { FrameMeter.dispose() }.onFailure { if (failure == null) failure = it }
            finished.countDown()
        }
    }
    if (android.os.Looper.myLooper() == android.os.Looper.getMainLooper()) restore.run()
    else {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        handler.post(restore)
        if (!finished.await(2, java.util.concurrent.TimeUnit.SECONDS)) {
            handler.removeCallbacks(restore)
            log("热重载停止：主线程未在两秒内完成旧布局还原")
            return false
        }
    }
    failure?.let { log("热重载停止：旧布局还原失败", it) }
    return failure == null
}
