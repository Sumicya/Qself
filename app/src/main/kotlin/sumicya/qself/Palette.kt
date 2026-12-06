// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.content.res.Resources

/**
 * Material Design 3 的取色与角色色。
 *
 * 原来取色只管一个强调色：[monet] 返回 system_accent1 的一个色，[wash] 按 22% 混进
 * 玻璃；面板里的标题、副标题、卡片、分隔线、按压反馈仍是写死的 0xFF1C1C1E /
 * 0xFF6E6E73。结果是「壁纸取色」打开后只有玻璃胶囊变色，设置面板看着还是旧样子。
 *
 * 这里按 MD3 的**角色**取色，不是拿一个强调色往灰里混。API 34 起系统直接提供每个
 * 角色的明暗两套资源（system_primary_light / system_surface_container_dark …），
 * 本模块 minSdk 36，直接读这些资源即可，不必自己从 13 级色阶推。
 *
 * 资源缺失（定制 ROM 或主题没提供）时退回 MD3 baseline 中性色——
 * 一定给得出颜色，面板不会因为取不到动态色而留白或崩。
 */
internal object Palette {
    /** 按主题缓存：除非切主题，这些色不变，而它们每次 draw 都会被读到。 */
    private var cachedNight: Boolean? = null
    private var cached: Roles? = null

    /**
     * MD3 角色色。字段名照 MD3 的 role 写，不改成语义名——
     * 改成语义名之后，没人能对着 MD3 文档核对哪个场景该用哪个角色。
     */
    internal class Roles(
        val surface: Int,
        val surfaceContainer: Int,
        val surfaceContainerHigh: Int,
        val onSurface: Int,
        val onSurfaceVariant: Int,
        val primary: Int,
        val onPrimary: Int,
        val primaryContainer: Int,
        val onPrimaryContainer: Int,
        val outline: Int,
        val outlineVariant: Int,
        val error: Int,
        val onError: Int,
    )

    /** 当前主题的角色色。没开「壁纸取色」就给 MD3 baseline，仍是同一套角色。 */
    fun roles(): Roles {
        val dark = night()
        cached?.let { if (cachedNight == dark) return it }
        val r = (if (on("壁纸取色")) dynamic(dark) else null) ?: neutral(dark)
        cached = r
        cachedNight = dark
        return r
    }

    /** 主题可能变了：面板每次打开前调一次，别拿旧主题的缓存画新主题。 */
    fun invalidate() {
        cached = null
        cachedNight = null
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
            surface = c("surface_container_lowest"),
            surfaceContainer = c("surface_container"),
            surfaceContainerHigh = c("surface_container_high"),
            onSurface = c("on_surface"),
            onSurfaceVariant = c("on_surface_variant"),
            primary = c("primary"),
            onPrimary = c("on_primary"),
            primaryContainer = c("primary_container"),
            onPrimaryContainer = c("on_primary_container"),
            outline = c("outline"),
            outlineVariant = c("outline_variant"),
            error = c("error"),
            onError = c("on_error"),
        )
    }.getOrNull()

    /** 没有动态色时的 MD3 baseline 中性色。不用纯黑纯白。 */
    private fun neutral(dark: Boolean): Roles = if (dark) Roles(
        surface = 0xFF141218.toInt(), surfaceContainer = 0xFF211F26.toInt(),
        surfaceContainerHigh = 0xFF2B2930.toInt(), onSurface = 0xFFE6E0E9.toInt(),
        onSurfaceVariant = 0xFFCAC4D0.toInt(), primary = 0xFFD0BCFF.toInt(),
        onPrimary = 0xFF381E72.toInt(), primaryContainer = 0xFF4F378B.toInt(),
        onPrimaryContainer = 0xFFEADDFF.toInt(), outline = 0xFF938F99.toInt(),
        outlineVariant = 0xFF49454F.toInt(), error = 0xFFF2B8B5.toInt(),
        onError = 0xFF601410.toInt(),
    ) else Roles(
        surface = 0xFFFEF7FF.toInt(), surfaceContainer = 0xFFF3EDF7.toInt(),
        surfaceContainerHigh = 0xFFECE6F0.toInt(), onSurface = 0xFF1D1B20.toInt(),
        onSurfaceVariant = 0xFF49454F.toInt(), primary = 0xFF6750A4.toInt(),
        onPrimary = 0xFFFFFFFF.toInt(), primaryContainer = 0xFFEADDFF.toInt(),
        onPrimaryContainer = 0xFF21005D.toInt(), outline = 0xFF79747E.toInt(),
        outlineVariant = 0xFFCAC4D0.toInt(), error = 0xFFB3261E.toInt(),
        onError = 0xFFFFFFFF.toInt(),
    )
}
