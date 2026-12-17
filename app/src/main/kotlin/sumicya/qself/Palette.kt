// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.content.res.Resources

/**
 * Material Design 3 的取色与角色色（含 Expressive 的 5 级容器阶梯）。
 *
 * 原来取色只管一个强调色：旧 Monet 路径返回 system_accent1 的一个色，[wash] 按 22% 混进
 * 玻璃；面板里的标题、副标题、卡片、分隔线、按压反馈仍是写死的 0xFF1C1C1E /
 * 0xFF6E6E73。结果是「壁纸取色」打开后只有玻璃胶囊变色，设置面板看着还是旧样子。
 *
 * 这里按 MD3 的**角色**取色，不是拿一个强调色往灰里混。API 34 起系统直接提供每个
 * 角色的明暗两套资源（system_primary_light / system_surface_container_dark …），
 * 本模块 minSdk 36，直接读这些资源即可，不必自己从 13 级色阶推。
 *
 * 角色名的白名单是照 android.jar 的 `android.R$color` 核过的（不是凭记忆写的）：
 * 该表里存在 system_surface / system_surface_container_lowest…highest /
 * system_secondary* / system_tertiary* / system_surface_variant / system_outline*。
 * MD3 的 inverseSurface 在系统资源里**没有**对应项（只有 text_primary_inverse 等文字色），
 * 所以这里不设该角色，需要反色的地方用 [tint] 叠在 onSurface 上。
 *
 * 资源缺失（定制 ROM 或主题没提供）时退回 MD3 baseline 中性色——
 * 一定给得出颜色，面板不会因为取不到动态色而留白或崩。
 */
internal object Palette {
    /** 按主题缓存：除非切主题，这些色不变，而它们每次 draw 都会被读到。 */
    private data class Snapshot(val dark: Boolean, val wallpaper: Boolean, val roles: Roles)
    @Volatile private var cached: Snapshot? = null

    /**
     * MD3 角色色。字段名照 MD3 的 role 写，不改成语义名——
     * 改成语义名之后，没人能对着 MD3 文档核对哪个场景该用哪个角色。
     *
     * 深度顺序（Expressive 用色阶代阴影）：
     * surfaceContainerLowest < Low < Container < High < Highest。
     */
    internal class Roles(
        val surface: Int,
        val surfaceContainerLowest: Int,
        val surfaceContainerLow: Int,
        val surfaceContainer: Int,
        val surfaceContainerHigh: Int,
        val surfaceContainerHighest: Int,
        val surfaceVariant: Int,
        val onSurface: Int,
        val onSurfaceVariant: Int,
        val primary: Int,
        val onPrimary: Int,
        val primaryContainer: Int,
        val onPrimaryContainer: Int,
        val secondary: Int,
        val onSecondary: Int,
        val secondaryContainer: Int,
        val tertiary: Int,
        val onTertiary: Int,
        val tertiaryContainer: Int,
        val outline: Int,
        val outlineVariant: Int,
        val error: Int,
        val onError: Int,
    )

    /** 当前主题的角色色。没开「壁纸取色」就给 MD3 baseline，仍是同一套角色。 */
    fun roles(dark: Boolean = night()): Roles {
        val wallpaper = on("壁纸取色")
        cached?.let { if (it.dark == dark && it.wallpaper == wallpaper) return it.roles }
        val r = (if (wallpaper) dynamic(dark) else null) ?: neutral(dark)
        cached = Snapshot(dark, wallpaper, r)
        return r
    }

    /** 主题可能变了：面板每次打开前调一次，别拿旧主题的缓存画新主题。 */
    fun invalidate() {
        cached = null
    }

    /**
     * 动态色：直接读系统给出的语义角色资源。
     *
     * 名字里的 light/dark 指**主题**，不是颜色深浅，所以夜用 _dark、日用 _light。
     * 任何一个角色取不到就整体放弃、走 baseline，不做「部分取到、部分补默认」——
     * 混着用会出现同一面板一半跟壁纸、一半是紫基线，比全不取色更难看。
     */
    private fun dynamic(dark: Boolean): Roles? = runCatching {
        val suffix = if (dark) "dark" else "light"
        fun c(role: String): Int {
            val id = Resources.getSystem().getIdentifier("system_${role}_$suffix", "color", "android")
            require(id != 0) { "缺少系统角色色 $role" }
            return Resources.getSystem().getColor(id, null)
        }
        Roles(
            surface = c("surface"),
            surfaceContainerLowest = c("surface_container_lowest"),
            surfaceContainerLow = c("surface_container_low"),
            surfaceContainer = c("surface_container"),
            surfaceContainerHigh = c("surface_container_high"),
            surfaceContainerHighest = c("surface_container_highest"),
            surfaceVariant = c("surface_variant"),
            onSurface = c("on_surface"),
            onSurfaceVariant = c("on_surface_variant"),
            primary = c("primary"),
            onPrimary = c("on_primary"),
            primaryContainer = c("primary_container"),
            onPrimaryContainer = c("on_primary_container"),
            secondary = c("secondary"),
            onSecondary = c("on_secondary"),
            secondaryContainer = c("secondary_container"),
            tertiary = c("tertiary"),
            onTertiary = c("on_tertiary"),
            tertiaryContainer = c("tertiary_container"),
            outline = c("outline"),
            outlineVariant = c("outline_variant"),
            error = c("error"),
            onError = c("on_error"),
        )
    }.getOrNull()

    /** 没有动态色时的 MD3 baseline。不用纯黑纯白（surfaceContainerLowest 在夜间也留一档）。 */
    private fun neutral(dark: Boolean): Roles = if (dark) Roles(
        surface = 0xFF141218.toInt(),
        surfaceContainerLowest = 0xFF0F0D13.toInt(),
        surfaceContainerLow = 0xFF1D1B20.toInt(),
        surfaceContainer = 0xFF211F26.toInt(),
        surfaceContainerHigh = 0xFF2B2930.toInt(),
        surfaceContainerHighest = 0xFF36343B.toInt(),
        surfaceVariant = 0xFF49454F.toInt(),
        onSurface = 0xFFE6E0E9.toInt(),
        onSurfaceVariant = 0xFFCAC4D0.toInt(),
        primary = 0xFFD0BCFF.toInt(),
        onPrimary = 0xFF381E72.toInt(),
        primaryContainer = 0xFF4F378B.toInt(),
        onPrimaryContainer = 0xFFEADDFF.toInt(),
        secondary = 0xFFCCC2DC.toInt(),
        onSecondary = 0xFF332D41.toInt(),
        secondaryContainer = 0xFF4A4458.toInt(),
        tertiary = 0xFFEFB8C8.toInt(),
        onTertiary = 0xFF492532.toInt(),
        tertiaryContainer = 0xFF633B48.toInt(),
        outline = 0xFF938F99.toInt(),
        outlineVariant = 0xFF49454F.toInt(),
        error = 0xFFF2B8B5.toInt(),
        onError = 0xFF601410.toInt(),
    ) else Roles(
        surface = 0xFFFEF7FF.toInt(),
        surfaceContainerLowest = 0xFFFFFFFF.toInt(),
        surfaceContainerLow = 0xFFF7F2FA.toInt(),
        surfaceContainer = 0xFFF3EDF7.toInt(),
        surfaceContainerHigh = 0xFFECE6F0.toInt(),
        surfaceContainerHighest = 0xFFE6E0E9.toInt(),
        surfaceVariant = 0xFFE7E0EC.toInt(),
        onSurface = 0xFF1D1B20.toInt(),
        onSurfaceVariant = 0xFF49454F.toInt(),
        primary = 0xFF6750A4.toInt(),
        onPrimary = 0xFFFFFFFF.toInt(),
        primaryContainer = 0xFFEADDFF.toInt(),
        onPrimaryContainer = 0xFF21005D.toInt(),
        secondary = 0xFF625B71.toInt(),
        onSecondary = 0xFFFFFFFF.toInt(),
        secondaryContainer = 0xFFE8DEF8.toInt(),
        tertiary = 0xFF7D5260.toInt(),
        onTertiary = 0xFFFFFFFF.toInt(),
        tertiaryContainer = 0xFFFFD8E4.toInt(),
        outline = 0xFF79747E.toInt(),
        outlineVariant = 0xFFCAC4D0.toInt(),
        error = 0xFFB3261E.toInt(),
        onError = 0xFFFFFFFF.toInt(),
    )

    // ---- 材质规格（非 MD3 角色：玻璃、阴影、遮罩的固定用色，仍是同一张色表）----

    /** 玻璃渐变高光（顶）：夜 25% 白，日 78% 白——HyperOS 玻璃高光规格，不随壁纸取色。 */
    fun glassTop(night: Boolean): Int = if (night) 0x40FFFFFF else 0xC8FFFFFF.toInt()

    /** 玻璃渐变高光（底）：夜 14% 白，日 55% 白。 */
    fun glassBottom(night: Boolean): Int = if (night) 0x24FFFFFF else 0x8CFFFFFF.toInt()

    /** 投影着色：夜 20% 黑，日 10% 黑（MD3 elevation 阴影基调）。 */
    fun shadow(night: Boolean): Int = if (night) 0x33000000 else 0x1A000000

    /** scrim 遮罩透明度：MD3 的 32% 角色色遮罩（配 [tint] 用）。 */
    const val SCRIM_ALPHA = 0x52

    /** 高光/阴影的 RGB 基色：配 [tint] 叠 alpha 当状态层，不许再裸写 255,255,255。 */
    const val SHADE_LIGHT = 0xFFFFFF
    const val SHADE_DARK = 0x000000
}

/**
 * 给角色色换透明度：MD3 的状态层（按压、悬停）都是「角色色 + 低 alpha 覆盖」，
 * 不是另写一个灰色常量。保留角色色的 RGB，只换 alpha 通道。
 */
internal fun tint(color: Int, alpha: Int): Int = (color and 0x00FFFFFF) or ((alpha and 0xFF) shl 24)
