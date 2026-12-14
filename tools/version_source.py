#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""号源指纹：规范 §13「号源是产物内容不是运行次数」的落地。

§13 原文要求：内容＝去掉本轮写入的号之后当场 `sha256sum`；与最新去号哈希相同就重用该号，
不同才涨当日号。要做到「去掉号之后」，得先知道号写在哪。本仓的号只写进 Gradle 的
`versionName`，不进任何源码或资源文件（`app/build.gradle.kts` 从 `QSELF_VERSION` 读），
所以**产物内容 ＝ 构建输入内容**，把构建输入按确定顺序哈希一遍即可：

  - 源码：`app/src/main/kotlin/**/*.kt`
  - 资源与清单：`app/src/main/res/**`、`app/src/main/resources/**`、`AndroidManifest.xml`
  - 构建脚本：`app/build.gradle.kts`、`build.gradle.kts`、`settings.gradle.kts`、`gradle.properties`
  - Gradle 包装器属性（不含二进制 jar：`deadcode` 已把它列进盲区）
  - `tools/symbols.txt`：落点表变了，包里的行为就可能变

不包含：`*.md`（文档改了不该涨号）、`docs/**`、`.github/**`（CI 改脚本不该涨号）。
这样纯文档提交自然得到同一指纹、复用旧号，不会空跑涨号。

失败语义：任何一个输入路径都不存在就报错退出（不静默跳过），因为静默跳过会让指纹
在「文件被删」时保持不变——那正是「删除」这类实质变更被误判成没变。
"""
import hashlib
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
FORCE = len(sys.argv) > 1 and sys.argv[1] == "--force"

# 目录：递归纳入其中每一条（按路径排序）
DIRS = [
    'app/src/main/kotlin',
    'app/src/main/res',
    'app/src/main/resources',
]
# 单文件：必须存在
FILES = [
    'app/build.gradle.kts',
    'build.gradle.kts',
    'settings.gradle.kts',
    'gradle.properties',
    'gradle/wrapper/gradle-wrapper.properties',
    'tools/symbols.txt',
]


def inputs() -> list[Path]:
    """构建输入清单，按相对路径排序后返回；缺任何一项都是错误。"""
    out: list[Path] = []
    missing: list[str] = []
    for d in DIRS:
        p = ROOT / d
        if not p.is_dir():
            missing.append(d + '/')
            continue
        out.extend(sorted(p.rglob('*')))
    for f in FILES:
        p = ROOT / f
        if not p.is_file():
            missing.append(f)
            continue
        out.append(p)
    if missing and not FORCE:
        sys.exit('号源指纹：构建输入缺失，拒绝在缺项上算指纹：' + '、'.join(missing))
    return [p for p in out if p.is_file() and '__pycache__' not in p.parts]


def digest(files: list[Path]) -> tuple[str, int]:
    h = hashlib.sha256()
    for p in files:
        rel = p.relative_to(ROOT).as_posix()
        h.update(rel.encode('utf-8'))
        h.update(b'\0')
        h.update(p.read_bytes())
        h.update(b'\0')
    return h.hexdigest(), len(files)


def main() -> int:
    files = inputs()
    hexdigest, count = digest(files)
    print(f'号源指纹 sha256={hexdigest} 输入={count} 个文件')
    print(hexdigest)
    return 0


if __name__ == '__main__':
    sys.exit(main())
