#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""号源（§6）：当日号来自最新有效产物名，去号内容哈希只决定这一轮是否出包。

§6 原文：版本格式为五段 yy.m.d.当日号.总序号；月日不带前导零，日期按 +08:00。第四段
当日号不是运行次数：最新有效产物从未过期的 Actions 产物名读取，与它同日则在其当日号上
加 1，跨日从 1 起。计算内容号源时去掉本轮写入的版本号后当场执行 sha256sum；比对用的旧
哈希由下载最新有效产物当场计算，不读接口给的摘要字段；含版本号的整包不作为号源。第五段
总序号固定等于本次 GitHub Actions 工作流的 `github.run_number`，不得从历史产物名称推导，
也不得手工补号或刷号。去号内容哈希与最新有效产物相同就不出包。

源码指纹、树指纹、构建输入哈希都不是号源：工具链变了、APK 变了，指纹还可能不变，
号就会被错误重用，与「不可复现则号涨」相反。判据只认产物本身：当场读 APK 字节。

本轮写入的号在 APK 里只有 manifest 两处：`android:versionName`（字符串）与
`android:versionCode`（整数），由打包器写入；按 AXML 结构解析后整条去掉（不靠字符串
匹配）。去掉后还要把其余条目翻一遍：任何条目里仍查得到版本串都算含号——dex 里的
`BuildConfig.VERSION_NAME` 是编译期常量，会被内联进字符串池，所以代码改成运行期从
模块自己的清单读版本，dex 里没有号。新包含号 → 拒绝出包；最新旧产物含号（旧口径
出的包）→ 不可比，按「不同」处理。

签名不是内容：v2/v3 签名块在 zip 条目之外，本就不进流；v1 的 `META-INF/MANIFEST.MF`
与同目录 `*.SF|*.RSA|*.DSA|*.EC` 排除（CI 每次新生成 debug 密钥；且 v1 清单里嵌着
含号条目的摘要，不排除就永远去不干净）。`META-INF/xposed/**` 是模块自己的文件，照常
计入；AGP 的 `META-INF/com/android/build/gradle/app-metadata.properties` 计入（工具链
变了它变，编号该涨）。

去号内容＝APK 计入条目按名排序，逐条写成 `[名][0][8 字节长度][去号后字节]` 拼成的流，
将该流送给系统 `sha256sum`。zip 压缩流、时间戳、条目录入顺序不进流，同一份内容重出同哈希。

子命令：
  digest <apk>   当场算这枚 APK 的去号哈希（含号就报出来，退出 1）
  candidate      写候选号：今日.当日号（同日＋1，跨日归 1）.GITHUB_RUN_NUMBER
  settle <apk>   新包去号哈希 vs 最新产物（下载后当场算）去号哈希，写 QSELF_UPLOAD：
                 相同 → false（保留本次候选号用于诊断，不上传）
                 不同 → true（出新包，号＝候选号）
"""
import io
import os
import re
import subprocess
import sys
import zipfile
from datetime import date, datetime, timedelta, timezone
from pathlib import Path

if __package__:
    from .manifest import read_manifest
else:
    from manifest import read_manifest

TZ = timezone(timedelta(hours=8))
PROJECT = 'Qself'
VERSION = re.compile(r'([0-9]{2})\.([1-9][0-9]?)\.([1-9][0-9]?)\.([1-9][0-9]*)\.([1-9][0-9]{0,9})')
MAX_CODE = 2_100_000_000
SIGNATURE_SUFFIXES = ('.SF', '.RSA', '.DSA', '.EC')


def version_key(version: str) -> tuple[int, ...]:
    match = VERSION.fullmatch(version)
    if not match:
        raise ValueError(f'版本不符合五段格式：{version}')
    key = tuple(map(int, match.groups()))
    date(2000 + key[0], key[1], key[2])
    if key[-1] > MAX_CODE:
        raise ValueError('总序号超出 Android 允许范围')
    return key


def _is_signature(entry: str) -> bool:
    if entry == 'META-INF/MANIFEST.MF':
        return True
    return entry.startswith('META-INF/') and '/' not in entry[len('META-INF/'):] \
        and entry.upper().endswith(SIGNATURE_SUFFIXES)


def sha256sum(content: bytes) -> str:
    """把去号内容流送给系统 sha256sum，不使用 API 摘要或语言库摘要。"""
    result = subprocess.run(['sha256sum'], input=content, capture_output=True)
    if result.returncode or not re.fullmatch(rb'[0-9a-f]{64}  -\n', result.stdout):
        sys.exit(f'sha256sum 失败（exit={result.returncode}）：{result.stderr.decode(errors="replace")[:200]}')
    return result.stdout.split(maxsplit=1)[0].decode('ascii')


def apk_digest(z: zipfile.ZipFile, expected: str | None = None) -> tuple[str, str | None, list[str]]:
    """取号前核对版本，再将清单中的版本字段移除。仅诊断命令可不传预期版本。"""
    names = sorted(z.namelist())
    if len(names) != len(set(names)):
        raise ValueError('APK 存在重名成员')
    if 'AndroidManifest.xml' not in names:
        raise ValueError('APK 缺少 AndroidManifest.xml')
    try:
        manifest = read_manifest(z.read('AndroidManifest.xml'))
    except ValueError as exc:
        raise ValueError(f'AndroidManifest.xml 解析失败：{exc}') from exc
    version = manifest.version_name
    if expected is not None:
        if version != expected:
            raise ValueError(f'APK 版本不符：期望 {expected}，实际 {version}')
        if version_key(version)[-1] != manifest.version_code:
            raise ValueError(f'APK versionCode={manifest.version_code} 与 {version} 不符')
    needles = (version.encode(), version.encode('utf-16le'))
    dirty, content = [], bytearray()
    for name in names:
        if _is_signature(name):
            continue
        body = manifest.normalized if name == 'AndroidManifest.xml' else z.read(name)
        if version in name or any(needle in body for needle in needles):
            dirty.append(name)
        content.extend(name.encode() + b'\0' + len(body).to_bytes(8, 'big'))
        content.extend(body)
    return version, None if dirty else sha256sum(bytes(content)), dirty


def de_numbered_digest(apk: bytes, expected: str | None = None) -> tuple[str, str | None, list[str]]:
    try:
        with zipfile.ZipFile(io.BytesIO(apk)) as archive:
            return apk_digest(archive, expected)
    except (ValueError, zipfile.BadZipFile) as error:
        sys.exit(f'拒绝取号：{error}')


def artifacts(repo: str) -> list[tuple[str, int]]:
    """现存未过期产物 (名, id)，分页取全；取不到就非 0 退出，不猜。"""
    run = subprocess.run(
        ['gh', 'api', '--paginate', f'repos/{repo}/actions/artifacts?per_page=100', '--jq',
         '.artifacts[] | select(.expired | not) | "\\(.id)\\t\\(.name)"'],
        capture_output=True, text=True)
    if run.returncode != 0:
        sys.exit(f'取产物清单失败（gh 退出码 {run.returncode}）：{run.stderr.strip()[:300]}')
    rows = []
    for line in run.stdout.splitlines():
        if line.strip():
            rid, name = line.split('\t', 1)
            rows.append((name, int(rid)))
    return rows


def latest(rows: list[tuple[str, int]]):
    """最新产物：五段名元组最大者 → (元组键, 版本串, id)；没有则 None。"""
    best = None
    for name, rid in rows:
        if not name.startswith(PROJECT + '-'):
            continue
        version = name[len(PROJECT) + 1:]
        try:
            key = version_key(version)
        except ValueError:
            continue
        if best is None or key > best[0]:
            best = (key, version, rid)
    return best


def next_version(prev: str | None, today: str, run_number: int) -> str:
    """候选号：第四段按日期递增；第五段严格使用本次 workflow run_number。"""
    if type(run_number) is not int or not 1 <= run_number <= MAX_CODE:
        raise ValueError(f'非法 GITHUB_RUN_NUMBER：{run_number!r}')
    daily = 1
    if prev is not None:
        *_, day, total = version_key(prev)
        if total == run_number:
            return prev
        if prev.startswith(today + '.'):
            daily = day + 1
    candidate = f'{today}.{daily}.{run_number}'
    version_key(candidate)
    return candidate


def previous_apk(repo: str, rid: int) -> bytes:
    """下载产物压缩包，取里面那枚 APK 的字节；取不到就非 0，不拿空当相同。"""
    run = subprocess.run(['gh', 'api', f'repos/{repo}/actions/artifacts/{rid}/zip'], capture_output=True)
    if run.returncode != 0:
        # gh 可能把短时签名下载地址写入 stderr；仅报告退出码，不泄漏 URL。
        sys.exit(f'下载最新产物 {rid} 失败（gh 退出码 {run.returncode}）')
    with zipfile.ZipFile(io.BytesIO(run.stdout)) as z:
        apks = [n for n in z.namelist() if n.endswith('.apk')]
        if len(apks) != 1:
            sys.exit(f'产物 {rid} 里应当恰好一枚 APK，实得 {apks}')
        return z.read(apks[0])


def settle_decision(repo: str, version: str, apk: bytes, run_number: int) -> tuple[bool, str, str]:
    """返回 (是否出新包, 最终版本号, 判定说明)；总序号始终是本次 run_number。"""
    try:
        total = version_key(version)[-1]
    except ValueError as error:
        sys.exit(f'候选号非法：{error}')
    if type(run_number) is not int or total != run_number:
        sys.exit(f'候选号末段必须等于本次 GITHUB_RUN_NUMBER={run_number}：{version}')
    _, cur, dirty = de_numbered_digest(apk, version)
    if dirty:
        left = '、'.join(dirty)
        sys.exit(f'新包去号没去干净：{version} 还留在这些条目里 {left}——含号整包不当号源，拒绝出包')
    best = latest(artifacts(repo))
    today = version.rsplit('.', 2)[0]
    if version != next_version(best[1] if best else None, today, run_number):
        sys.exit('最新产物与候选号不一致，停止上传')
    if best is None:
        return True, version, f'无现存产物可比（去号哈希 {cur}）→ 出新包'
    _, prev_version, rid = best
    _, prev, _ = de_numbered_digest(previous_apk(repo, rid), prev_version)
    if prev is None:
        return True, version, f'最新产物 {prev_version} 含号（旧口径的包），去号哈希不可算 → 不可比，出新包'
    if prev == cur:
        return False, version, f'去号哈希与最新产物 {prev_version} 相同（{cur}），不上传'
    return True, version, f'去号哈希 本轮 {cur} ≠ 最新产物 {prev_version} {prev} → 内容变化，出新包 {version}'


def write_env(values: dict[str, str]) -> None:
    path = os.environ.get('GITHUB_ENV')
    if path:
        with open(path, 'a') as env:
            for key, value in values.items():
                env.write(f'{key}={value}\n')
    else:
        print(' '.join(f'{k}={v}' for k, v in values.items()))


def main() -> int:
    cmd = sys.argv[1] if len(sys.argv) > 1 else ''
    if cmd == 'digest':
        version, digest, dirty = de_numbered_digest(Path(sys.argv[2]).read_bytes())
        if dirty:
            left = '、'.join(dirty)
            print(f'含号整包不当号源：{version} 还留在 {left}')
            return 1
        print(f'去号哈希：版本 {version} → {digest}')
    elif cmd == 'candidate':
        now = datetime.now(TZ)
        today = f'{now.year % 100:02d}.{now.month}.{now.day}'
        best = latest(artifacts(os.environ['REPO']))
        prev = best[1] if best else None
        run_number = int(os.environ.get('GITHUB_RUN_NUMBER', '0'))
        version = next_version(prev, today, run_number)
        print(f'候选号：最新产物 {prev or "无"} → {version}')
        write_env({'QSELF_VERSION': version, 'VERSION_CODE': str(run_number)})
    elif cmd == 'settle':
        upload, version, why = settle_decision(
            os.environ['REPO'], os.environ['QSELF_VERSION'], Path(sys.argv[2]).read_bytes(),
            int(os.environ.get('GITHUB_RUN_NUMBER', '0')))
        print('定号：' + why)
        write_env({'QSELF_UPLOAD': 'true' if upload else 'false', 'QSELF_VERSION': version})
    else:
        print(__doc__)
        return 1
    return 0


if __name__ == '__main__':
    sys.exit(main())
