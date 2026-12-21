#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""尺寸令牌扫描：Miuix.kt 之外不许出现裸 dp/sp 尺寸字面量。

为什么需要：Miuix.kt 是形状、间距、线宽、字阶的唯一来源（「UI 尺寸只许加进
Miuix.kt，不许新建第二套」）。同一个数字散在十几个文件里，改一处漏九处，
做出来的界面各说各话——这正是当初立 Miuix 的原因。编译器不区分「尺寸」和
普通数字，所以要有这道闸：2026-12-19 审计在主码抓到 30 处裸数 ×dp、
4 处本地尺寸常量，全部收进 Miuix 后由本脚本钉住不复发。

判据（结构化，先剥离注释与字符串再扫；字符串模板 ${...} 里的表达式按真代码算）：
  R1 裸数 × …dp    如 `50 * bar.dp`、`18f * v.dp`、`4f * (view.get()?.dp ?: 3f)`
  R2 dp × 裸数     如 `bar.dp * 2`
  R3 COMPLEX_UNIT_SP 后跟裸数，如 setTextSize(…SP, 17.5f)
  R4 textSize = 裸数（Paint 直写）
  R5 Miuix.kt 之外以 _DP / _SP 结尾的 const val 尺寸常量（第二套令牌）

不算尺寸（防误伤，self-test 逐条钉住）：
  - 注释、普通字符串里的数字；模板 ${...} 除外，那是真代码
  - Miuix.语义名 × dp、令牌 × 2 这类令牌派生
  - 24 格画布里的路径坐标（MenuGlyph 在 canvas.scale(size/24f) 里画线，
    格距随 ICON_DP 一起缩放，不是固定尺寸）
  - 百分比、进度、缩放、时长、prefs 键、density 兜底值
  - app/src/test（测试夹具不渲染；主码与测试分开统计）

范围：app/src/main/kotlin/**/*.kt，排除 Miuix.kt（令牌本体）。
退出码：0 干净；1 有违例（文件:行: 规则: 该行原文）。
--self-test：仓内造红绿反例，证明判据不是空转；期望值手写，不取自被检逻辑。
"""
import argparse
import os
import re
import sys
import tempfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))

RULES = {
    # 数字后跟 * 且同一无逗号跨度内出现 dp：覆盖 `50 * bar.dp`、`4f * (a?.dp ?: 3f)`。
    "R1": re.compile(r"(?<![\w.$])\d+(?:\.\d+)?f?\s*\*\s*[^,;+\n]*?\bdp\b"),
    # dp 后跟 * 数字：覆盖反写 `bar.dp * 2`。
    "R2": re.compile(r"\bdp\b\s*\*\s*(?<![\w.$])\d+(?:\.\d+)?f?"),
    # 真 JUnit/Android 的 SP 单位后面直接跟裸数。
    "R3": re.compile(r"COMPLEX_UNIT_SP\s*,\s*(?<![\w.$])\d+(?:\.\d+)?f?"),
    # Paint.textSize 直写裸数（派生式 `size * 0.44f` 不带裸数，不会命中）。
    "R4": re.compile(r"(?<!\w)textSize\s*=\s*\d+(?:\.\d+)?f?"),
    # 尺寸常量命名习惯以 _DP / _SP 收尾；值必须是数字才算（字符串键不算）。
    "R5": re.compile(r"const val\s+[A-Za-z0-9_]*_(?:DP|SP)\s*=\s*\d"),
}


def strip_noise(text: str) -> str:
    """注释与字符串本体置空（保换行，行号不错位）；模板 ${...} 表达式原样保留。"""
    res = list(text)
    n = len(text)

    def blank(a: int, b: int) -> None:
        for k in range(a, min(b, n)):
            if res[k] != "\n":
                res[k] = " "

    def eat_string(start: int) -> int:
        triple = text.startswith('"""', start)
        j = start + (3 if triple else 1)
        body = j
        while j < n:
            if triple and text.startswith('"""', j):
                blank(body, j)
                return j + 3
            if not triple:
                if text[j] == "\\":
                    j += 2
                    continue
                if text[j] == '"':
                    blank(body, j)
                    return j + 1
            if text[j] == "$" and j + 1 < n and text[j + 1] == "{":
                blank(body, j)  # 置空到 ${ 之前；模板表达式本身是真代码，保留
                depth, k = 1, j + 2
                while k < n and depth:
                    if text[k] == "{":
                        depth += 1
                    elif text[k] == "}":
                        depth -= 1
                    k += 1
                j = k
                body = k
                continue
            j += 1
        blank(body, n)
        return n

    i = 0
    while i < n:
        c = text[i]
        if c == "/" and i + 1 < n and text[i + 1] == "/":
            j = text.find("\n", i)
            j = n if j < 0 else j
            blank(i, j)
            i = j
        elif c == "/" and i + 1 < n and text[i + 1] == "*":
            start = i
            depth, i = 1, i + 2
            while i < n and depth:
                if text.startswith("/*", i):
                    depth += 1
                    i += 2
                elif text.startswith("*/", i):
                    depth -= 1
                    i += 2
                else:
                    i += 1
            blank(start, i)
        elif c == '"':
            i = eat_string(i)
        elif c == "'":
            j = i + 1
            while j < n and text[j] != "'":
                if text[j] == "\\":
                    j += 1
                j += 1
            end = min(j + 1, n)
            blank(i, end)
            i = end
        else:
            i += 1
    return "".join(res)


def scan_text(code: str):
    """返回 [(规则, 行号, 该行原文)]，行号 1 起，按行号排序。"""
    stripped = strip_noise(code)
    lines = code.splitlines()
    hits = []
    for name, rx in RULES.items():
        for m in rx.finditer(stripped):
            ln = stripped.count("\n", 0, m.start()) + 1
            src = lines[ln - 1].strip() if ln <= len(lines) else ""
            hits.append((name, ln, src))
    hits.sort(key=lambda h: (h[1], h[0]))
    return hits


def scan_files(root: str):
    """扫描 root 下 app/src/main/kotlin/**/*.kt，排除 Miuix.kt。"""
    hits = []
    base = os.path.join(root, "app", "src", "main", "kotlin")
    for dirpath, _dirnames, filenames in os.walk(base):
        for fn in sorted(filenames):
            if not fn.endswith(".kt") or fn == "Miuix.kt":
                continue
            path = os.path.join(dirpath, fn)
            with open(path, encoding="utf-8") as f:
                code = f.read()
            rel = os.path.relpath(path, root)
            for rule, ln, src in scan_text(code):
                hits.append(f"{rel}:{ln}: {rule}: {src}")
    return hits


# (说明, 源码, 期望命中数)。期望值手写，不取自被检函数。
SELF_CASES = [
    ("R1 整数乘 dp", "val h = (50 * bar.dp)", 1),
    ("R1 浮点乘 dp", "val r = 18f * v.dp", 1),
    ("R1 括号链与 density 兜底只算一次", "val o = 4f * (view.get()?.dp ?: 3f)", 1),
    ("R1 字符串模板里是真代码", 'val s = "${(40 * host.dp)}"', 1),
    ("R2 反写 dp 乘裸数", "val z = bar.dp * 2", 1),
    ("R3 SP 单位跟裸数", "tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f)", 1),
    ("R4 Paint textSize 直写", "p.textSize = 14f", 1),
    ("R5 尺寸常量第二套", "private const val FOO_PAD_DP = 6f", 1),
    ("注释里的写法不算", "// 尺寸 50 * bar.dp 只是说明", 0),
    ("普通字符串不算", 'val msg = "50 * bar.dp"', 0),
    ("令牌乘 dp 合法", "val h = (Miuix.HEADER_H_DP * bar.dp)", 0),
    ("令牌乘 2 合法", "val w = Miuix.GAP_S * 2", 0),
    ("除法取密度合法", "val u = width / bar.dp", 0),
    ("24 格画布路径坐标不算", "canvas.scale(size / 24f, size / 24f); canvas.drawLine(4f, y, 20f, y, p)", 0),
    ("派生字号合法", "p.textSize = size * 0.44f", 0),
    ("键名含 _SP 不是尺寸", 'internal const val PTT_SPEED_KEY = "ptt_play_speed"', 0),
    ("density 兜底值不是尺寸", "val d = view?.dp ?: 3f", 0),
    ("真包注释带 dp 不算", "// 标题栏高度 = 50dp + 补进去的安全区高度", 0),
]


def self_test() -> int:
    bad = 0
    for name, code, expect in SELF_CASES:
        got = len(scan_text(code))
        ok = got == expect
        bad += 0 if ok else 1
        print(f"{name}：期望命中 {expect}，实得 {got} —— {'通过' if ok else '失败：与手写常量不符'}")

    # 文件级：Miuix.kt 整文件豁免；同树 Bad/Good 分别命中与干净。
    with tempfile.TemporaryDirectory() as tmp:
        pkg = os.path.join(tmp, "app", "src", "main", "kotlin", "sumicya", "qself")
        os.makedirs(pkg)
        with open(os.path.join(pkg, "Miuix.kt"), "w", encoding="utf-8") as f:
            f.write("internal object Miuix {\n    const val CARD_DP = 18f\n}\n")
        with open(os.path.join(pkg, "Bad.kt"), "w", encoding="utf-8") as f:
            f.write("val h = (50 * bar.dp)\nval t = tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17.5f)\n")
        with open(os.path.join(pkg, "Good.kt"), "w", encoding="utf-8") as f:
            f.write("val h = (Miuix.CARD_DP * bar.dp)\nval t = tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, Miuix.TEXT_S)\n")
        hits = scan_files(tmp)
        ok = len(hits) == 2 and all("Miuix.kt" not in h for h in hits)
        bad += 0 if ok else 1
        print(f"文件级豁免与命中：期望 2 条且不含 Miuix.kt，实得 {len(hits)} 条 —— {'通过' if ok else '失败'}")

    print(f"自检：{len(SELF_CASES) + 1} 组，{len(SELF_CASES) + 1 - bad} 组符合，{bad} 组不符")
    return 1 if bad else 0


def main() -> int:
    ap = argparse.ArgumentParser(description="Miuix.kt 之外的裸 dp/sp 尺寸字面量扫描")
    ap.add_argument("--self-test", action="store_true", help="只跑仓内红绿反例")
    args = ap.parse_args()
    if args.self_test:
        return self_test()
    hits = scan_files(ROOT)
    for h in hits:
        print(h)
    if hits:
        print(f"尺寸令牌违例 {len(hits)} 处：裸尺寸只许定义在 Miuix.kt，调用处只写语义名。")
        return 1
    print("尺寸令牌：Miuix.kt 之外无裸 dp/sp 字面量。")
    return 0


if __name__ == "__main__":
    sys.exit(main())
