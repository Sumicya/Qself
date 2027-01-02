// SPDX-License-Identifier: GPL-3.0-or-later
package sumicya.qself

import android.content.SharedPreferences
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * 开关读缓存的行为，用会数数的假 SharedPreferences 来验。
 *
 * 为什么要这组测试：on() 在真机上是热路径（会话列表滚动时 dispatchDraw 每帧问一次）。
 * 「加了缓存」这件事本身没有判据——缓存写错会有两种坏法，两种这里都有对应用例：
 *  ① 缓存了却不失效 → 用户关掉开关不生效（比没有缓存更糟）；
 *  ② 失效了但没重新读 → 关掉后又自己打开。
 */
class SwitchTest {

    /** 只实现 on() 用得到的那几个成员；每个 getBoolean 都记账。 */
    private class CountingPrefs(private val values: MutableMap<String, Boolean>) : SharedPreferences {
        var reads = 0
            private set

        override fun getBoolean(key: String, defValue: Boolean): Boolean {
            reads++
            return values[key] ?: defValue
        }

        override fun getAll(): MutableMap<String, *> = values
        override fun getString(key: String, defValue: String?): String? = defValue
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String, defValue: Int): Int = defValue
        override fun getLong(key: String, defValue: Long): Long = defValue
        override fun getFloat(key: String, defValue: Float): Float = defValue
        override fun contains(key: String): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException("只读替身")
        override fun registerOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(l: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }

    /** 把 store() 换成替身：装着 on() 之前，装完必须还原，免得污染同进程里别的用例。 */
    private fun <T> withPrefs(prefs: CountingPrefs, block: () -> T): T {
        val saved = storeOverride
        storeOverride = { prefs }
        try {
            return block()
        } finally {
            storeOverride = saved
        }
    }

    @Test fun valueChangeTakesEffectOnTheNextRead() {
        // on() 不缓存：改了 prefs 下一次读就得是新值，否则关开关不生效。
        val values = mutableMapOf<String, Boolean>("玻璃底栏" to true)
        withPrefs(CountingPrefs(values)) {
            assertTrue(on("玻璃底栏"))
            values["玻璃底栏"] = false
            assertFalse(on("玻璃底栏"), "改了 prefs 之后下一次读必须变")
        }
    }

    @Test fun unregisteredSwitchFallsBackToDefaultWithoutCachePoisoning() {
        val prefs = CountingPrefs(mutableMapOf())
        withPrefs(prefs) {
            // 清单里没有的名字，按默认开启，且不会因为「读到 null」把别的开关带坏。
            assertTrue(on("不存在的开关名"))
            assertTrue(on("玻璃底栏"))
        }
    }

    @Test fun failedFeatureReadsAsOffEvenIfPrefsSaysOn() {
        val prefs = CountingPrefs(mutableMapOf("连发合并" to true))
        failed += "连发合并"
        try {
            withPrefs(prefs) {
                assertFalse(on("连发合并"), "装失败的功能必须报关，否则面板与行为对不上")
            }
        } finally {
            failed -= "连发合并"
        }
    }

    @Test fun reinstallAfterFailureMustNotReadTheStaleVerdict() {
        // 真实事故形态：装失败被判 false；热重载后重装成功，若失败判定没清掉，
        // on() 仍答 false，用户看到开关是开的、功能却不生效。
        val prefs = CountingPrefs(mutableMapOf("连发合并" to true))
        withPrefs(prefs) {
            failed += "连发合并"
            assertFalse(on("连发合并"))

            // 重装成功：failed 里删掉它
            failed -= "连发合并"
            assertTrue(on("连发合并"), "重装成功之后必须读到开")
        }
    }

    @Test fun installOneRecordsFailureAndSuccessWithoutDuplicates() {
        // 直接走产品路径 installOne，不用任何替身。
        val boom = Feature("测试装失败", true, "夹具", { error("故意的") })
        val ok = Feature("测试装成功", true, "夹具", { })

        val before = failed.size
        assertTrue(installOne(boom).contains("✗测试装失败"), "失败的那项要写进 failed")
        assertTrue("测试装失败" in failed, "失败的项必须在 failed 里")
        assertTrue(failures["测试装失败"]?.contains("故意的") == true, "失败原因要留档")

        assertTrue(installOne(ok).contains("✓测试装成功"), "成功的那项报告里是 ✓")
        assertTrue("测试装成功" !in failed, "成功的不该进 failed")
        assertEquals(before + 1, failed.size, "failed 只多了一条")

        failed -= "测试装失败"; failures -= "测试装失败"
    }

    // ── Palette.kt：玻璃选中态必须直接使用 MD3 动态容器角色 ────────────────

    @Test fun glassHighlightUsesMd3ContainerRoles() {
        val roles = Palette.Roles(
            surface = 0, surfaceContainerLowest = 0, surfaceContainerLow = 0,
            surfaceContainer = 0, surfaceContainerHigh = 0, surfaceContainerHighest = 0,
            surfaceVariant = 0, onSurface = 0, onSurfaceVariant = 0,
            primary = 0, onPrimary = 0, primaryContainer = 0xFF123456.toInt(),
            onPrimaryContainer = 0, secondary = 0, onSecondary = 0,
            secondaryContainer = 0xFF654321.toInt(), tertiary = 0, onTertiary = 0,
            tertiaryContainer = 0, outline = 0, outlineVariant = 0, error = 0, onError = 0,
        )
        assertEquals(tint(roles.primaryContainer, 0xE8), Palette.glassTop(roles))
        assertEquals(tint(roles.secondaryContainer, 0xD8), Palette.glassBottom(roles))
    }

    @Test fun inputDecorationRefreshUsesTheSameSwitchAsItsCreationPath() {
        assertTrue(inputDecorationEnabled(pillOnly = false, inputPillOn = false, glassBarOn = true))
        assertFalse(inputDecorationEnabled(pillOnly = true, inputPillOn = false, glassBarOn = true))
        assertTrue(inputDecorationEnabled(pillOnly = true, inputPillOn = true, glassBarOn = false))
        assertFalse(inputDecorationEnabled(pillOnly = false, inputPillOn = false, glassBarOn = false))
    }

    // ── Perf.kt 的 CostMeter ─────────────────────────────────────────────────

    @Test fun costMeterCountsEveryCallAndAveragesPerCall() {
        CostMeter.reset()
        // add 的第二个参数是「开始时刻」，它算的是 nanoTime - start，所以传「现在」得到约 0。
        // 想要确定的耗时，就传一个过去的时刻。
        val past = System.nanoTime() - 2_000_000L   // 2ms 前
        repeat(4) { CostMeter.add(COST_GLASS, past) }
        val line = CostMeter.line()
        assertTrue(line.contains("玻璃合成"), "应当报出这一环，实得「$line」")
        assertTrue(line.contains("4 次"), "次数应当是 4，实得「$line」")
        CostMeter.reset()
        assertFalse(CostMeter.line().contains("玻璃合成"), "reset 之后不该再有这一环")
    }

    @Test fun costMeterIgnoresOutOfRangeSlots() {
        CostMeter.reset()
        // 越界的槽应当被安静忽略，而不是抛 ArrayIndexOutOfBounds——那是绘制路径里的崩溃。
        CostMeter.add(-1, System.nanoTime())
        CostMeter.add(999, System.nanoTime())
        assertTrue(CostMeter.line().isEmpty(), "越界槽不该产生输出")
    }

    @Test fun costMeterTakeResetsAndReturnsTheSameText() {
        CostMeter.reset()
        CostMeter.add(COST_LIST, System.nanoTime() - 1_000_000L)
        val taken = CostMeter.take()
        assertTrue(taken.contains("消息几何"), "take 应当返回刚才那一段的归因")
        assertTrue(CostMeter.line().isEmpty(), "take 之后计数被清零")
    }

    @Test fun costMeterCountsAreNotLostWhenTwoThreadsAdd() {
        /*
         * 诚实说明：这条测的是「计数不丢」，**不是**「没有撕裂读」。
         *
         * 撕裂读（一个线程读到另一个线程写了一半的 long）在 64 位 JVM 上复现不出来——
         * 我把 AtomicLong 改回 LongArray 连跑三次，101 条照样全绿。真机 32 位进程上
         * `nanos[slot] += x` 才是三步非原子操作。
         *
         * 所以这一条的判据只能是：多线程并发 add 之后，总次数等于调用次数。
         * 原实现用 LongArray 时，`counts[slot]++` 也会丢更新——那一条是真测得到的。
         */
        CostMeter.reset()
        val threads = 4
        val perThread = 5_000
        val pool = (1..threads).map {
            Thread { repeat(perThread) { CostMeter.add(COST_HEADER, System.nanoTime()) } }
        }
        pool.forEach { it.start() }
        pool.forEach { it.join(10_000) }

        val line = CostMeter.line()
        val expected = threads * perThread
        assertTrue(line.contains("$expected 次"), "总次数应当是 $expected，实得「$line」")
    }
}
