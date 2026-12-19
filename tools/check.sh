#!/bin/bash
# 没有 Android SDK / Gradle 的机器上做类型检查 + 跑 ProtoTest（CI 之外的快速回路）。
# 第一次跑会把 kotlinc（npm）、JRE（PyPI jdk4py）、android.jar、libxposed 源码拉到 ~/.cache/qself-tc。
set -euo pipefail
T=${QSELF_TC:-$HOME/.cache/qself-tc}
R=$(cd "$(dirname "$0")/.." && pwd)
mkdir -p "$T" && cd "$T"
[ -x kotlinc/bin/kotlinc ] || { npm pack kotlin-compiler@2.4.20 --silent >/dev/null 2>&1; tar xzf kotlin-compiler-2.4.20.tgz; mv package kotlinc; chmod +x kotlinc/bin/*; }
[ -x jdk4py/jdk4py/java-runtime/bin/java ] || { pip download --quiet --no-deps -d . jdk4py; mkdir -p jdk4py; (cd jdk4py && unzip -qo ../jdk4py-*.whl); chmod +x jdk4py/jdk4py/java-runtime/bin/*; }
[ -f android.jar ] || gh api "repos/Sable/android-platforms/contents/android-36/android.jar" -H "Accept: application/vnd.github.raw" > android.jar
[ -d libxposed-api ] || git clone -q --depth 1 https://github.com/Ahmoze/libxposed-api
mkdir -p stubs/io/github/libxposed/annotation stubs/androidx/annotation kstub
printf 'package io.github.libxposed.annotation;\npublic @interface InternalApi {}\n' > stubs/io/github/libxposed/annotation/InternalApi.java
printf 'package io.github.libxposed.annotation;\npublic @interface SinceApi { int value(); }\n' > stubs/io/github/libxposed/annotation/SinceApi.java
for a in NonNull Nullable; do printf 'package androidx.annotation;\npublic @interface %s {}\n' $a > stubs/androidx/annotation/$a.java; done
cat > kstub/junit.kt <<'EOK'
package org.junit
@Retention(AnnotationRetention.RUNTIME) @Target(AnnotationTarget.FUNCTION)
annotation class Test
object Assert {
    @JvmStatic fun assertTrue(b: Boolean) { if (!b) throw AssertionError("expected true") }
    @JvmStatic fun assertFalse(b: Boolean) { if (b) throw AssertionError("expected false") }
    @JvmStatic fun assertTrue(msg: String, b: Boolean) { if (!b) throw AssertionError(msg) }
    @JvmStatic fun assertFalse(msg: String, b: Boolean) { if (b) throw AssertionError(msg) }
    @JvmStatic fun assertEquals(a: Any?, b: Any?) { if (a != b) throw AssertionError("expected $a, got $b") }
    // 替身必须和 JUnit 4.13.2 语义一致：两参 assertEquals(double, double) 在真包里就是一句 fail(...)，
    // 不看数值。这里升成编译错误 —— 本地一写就红，别再把「本地全绿、CI 必红」留到推送后才发现。
    @Deprecated("JUnit 4.13 起两参浮点断言一律失败，用 assertEquals(expected, actual, delta)",
        level = DeprecationLevel.ERROR)
    @JvmStatic fun assertEquals(a: Double, b: Double): Unit =
        throw AssertionError("Use assertEquals(expected, actual, delta) to compare floating-point numbers")
    @JvmStatic fun assertEquals(a: Double, b: Double, delta: Double) {
        if (a.compareTo(b) != 0 && Math.abs(a - b) > delta) throw AssertionError("expected $a ±$delta, got $b")
    }
    // 真包 r4.13.2 的 Assert.java 有 assertEquals(float, float, float)（floatIsDifferent 判据：
    // NaN 相等、无穷按值比、其余差值超 delta 才红）。替身漏了这个重载，浮点 delta 断言在本地
    // 编不过、CI 真包却是绿的——替身必须与真包同重载集，缺一个就是假闸门。
    @JvmStatic fun assertEquals(a: Float, b: Float, delta: Float) {
        if (a.compareTo(b) != 0 && Math.abs(a - b) > delta) throw AssertionError("expected $a ±$delta, got $b")
    }
    @JvmStatic fun assertSame(a: Any?, b: Any?) { if (a !== b) throw AssertionError("expected same") }
    @JvmStatic fun assertArrayEquals(a: ByteArray, b: ByteArray) { if (!a.contentEquals(b)) throw AssertionError("arrays differ: ${a.toList()} vs ${b.toList()}") }
}
EOK
cat > kstub/run.kt <<'EOK'
import org.junit.Test

/**
 * 显式列测试类：android.jar 里大量类只有签名没有实现，反射扫全包会在
 * getDeclaredMethods 上 NoClassDefFoundError。列清单是不得已，但配一道自检——
 * 仓里有、清单里没有的测试类，这里直接报错，不让它静默不跑。
 */
val SUITES = listOf("ProtoTest", "SwitchTest")

fun main() {
    val pkg = "sumicya.qself"
    val root = java.io.File(Unit::class.java.getResource("/" + pkg.replace('.', '/'))!!.toURI())
    val present = root.listFiles { f -> f.isFile && f.name.endsWith("Test.class") }
        ?.map { it.name.removeSuffix(".class") }?.toSet().orEmpty()
    val missing = present - SUITES.toSet()
    if (missing.isNotEmpty()) {
        println("有测试类没列进 SUITES，不会被跑到：${missing.sorted()}")
        System.exit(1)
    }
    var n = 0
    for (name in SUITES) {
        val c = Class.forName("$pkg.$name")
        val instance = c.getDeclaredConstructor().newInstance()
        for (m in c.declaredMethods.filter { it.isAnnotationPresent(Test::class.java) }.sortedBy { it.name }) {
            try { m.invoke(instance); n++ }
            catch (e: java.lang.reflect.InvocationTargetException) {
                println("FAIL ${c.simpleName}.${m.name}: ${e.cause}"); e.cause?.printStackTrace(); System.exit(1)
            }
        }
    }
    println("$n tests passed")
}
EOK
export JAVA_HOME=$T/jdk4py/jdk4py/java-runtime PATH=$T/jdk4py/jdk4py/java-runtime/bin:$PATH
JAVA=$(find "$T/libxposed-api/api/src/main/java" "$T/stubs" -name "*.java")
rm -rf "$T/t"
kotlinc/bin/kotlinc -jvm-target 21 -cp android.jar -d "$T/t" "$R"/app/src/main/kotlin/sumicya/qself/*.kt "$R"/app/src/test/kotlin/sumicya/qself/*.kt kstub/junit.kt kstub/run.kt $JAVA 2>&1 | tee "$T/compile-all.log"
echo "compiled: $(find "$T/t/sumicya/qself" -type f -name '*.class' | wc -l) classes"
# android.jar 必须进运行期 classpath：SwitchTest 的假 SharedPreferences 要真接口才能实现，
# 少了它编译期能过、运行期 NoClassDefFoundError。
java -cp "$T/t:$T/kotlinc/lib/kotlin-stdlib.jar:$T/android.jar" RunKt
# 残留扫描：声明没人用、import 没人提、prefs 键只有一面，一律当失败——这类东西编译器不报。
python3 "$R/tools/deadcode.py"
# 尺寸令牌：Miuix.kt 之外的裸 dp/sp 字面量＝第二套尺寸源，一律红；先自检判据再扫实仓。
python3 "$R/tools/dimscan.py" --self-test
python3 "$R/tools/dimscan.py"
# 附录 B 工作流字段：name/注释/env/并发组/清理 job/中文名/产物三件套/uses 钉 SHA。
# 这些字段漂了不影响编译，只影响出包与清理的正确性，所以必须单独查。
python3 "$R/tools/workflow_check.py"
# 数字来源检查的自检：四组造反例必须全部命中，证明它不是在空转。
python3 "$R/tools/number_source.py" --self-test
# 重写不变量：拿 HEAD 的源码当基准，比工作树。少了任何一个 QQ 名字/字段/键就红。
# 这些名字是字符串，编译器不管；写错一个字符真机就静默失效一块功能。
python3 "$R/tools/rewrite_invariant.py" --self-test
python3 - "$R" <<'PYEOF'
import os, subprocess, sys, tempfile, shutil
root = sys.argv[1]
src = os.path.join(root, "app/src/main/kotlin")
work = tempfile.mkdtemp()          # 不用 with：基准 json 要在块外还能读
try:
    # 直接从 git 解出 HEAD 的那份源码，不用切分支、不碰工作树。
    archive = subprocess.run(["git", "-C", root, "archive", "HEAD", "app/src/main/kotlin"],
                             capture_output=True, check=True).stdout
    tar = os.path.join(work, "head.tar")
    open(tar, "wb").write(archive)
    subprocess.run(["tar", "-xf", tar, "-C", work], check=True)
    baseline = os.path.join(work, "baseline.json")
    subprocess.run([sys.executable, os.path.join(root, "tools/rewrite_invariant.py"),
                    "--root", os.path.join(work, "app/src/main/kotlin"), "--save", baseline],
                   check=True, stdout=subprocess.DEVNULL)
    code = subprocess.run([sys.executable, os.path.join(root, "tools/rewrite_invariant.py"),
                           "--root", src, "--check", baseline]).returncode
finally:
    shutil.rmtree(work, ignore_errors=True)
sys.exit(code)
PYEOF
# 检讨不入库：草稿只进 /tmp，贴完删。索引里有、或磁盘上有这个目录，都红。
# 事故：2026-12-07 把 11 篇检讨提交进仓（10 个文件 4,987 行 353,635 B），删于 9affe20b。
if [ -n "$(git -C "$R" ls-files -- 检讨)" ] || [ -d "$R/检讨" ]; then
    echo "检讨不入库：仓库里出现了 检讨/（索引或磁盘）。草稿放 /tmp，贴完删。" >&2
    exit 1
fi
# CI 的落点核对照样跑这两条 Python 回归：本地漏掉它们，推送后才发现等于拿 CI 当编译器。
cd "$R" && python3 -m unittest discover -s app/src/test/python -p 'test_*.py'
