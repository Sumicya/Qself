#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-or-later
"""在本地和 CI 逐字节核对本次 APK 的入口、许可及版本。"""
import hashlib
import io
import os
from pathlib import Path
from zipfile import ZipFile

from version_source import apk_digest

ROOT = Path(__file__).resolve().parents[1]
FILES = {
    'assets/GPL-3.0.txt': ROOT / 'LICENSE',
    'assets/LICENSE-Apache-2.0.txt': ROOT / 'third_party/LICENSE-Apache-2.0.txt',
    'assets/NOTICE.md': ROOT / 'third_party/NOTICE.md',
    **{f'META-INF/xposed/{name}': ROOT / 'app/src/main/resources/META-INF/xposed' / name
       for name in ('java_init.list', 'module.prop', 'scope.list')},
}


def check(apk: bytes, expected: str) -> str:
    with ZipFile(io.BytesIO(apk)) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            raise ValueError('APK 有重复条目')
        if 'assets/xposed_init' in names:
            raise ValueError('APK 含旧入口 assets/xposed_init')
        for name, path in FILES.items():
            if name not in names or archive.read(name) != path.read_bytes():
                raise ValueError(f'APK 缺失文件或内容与仓库不一致：{name}')
        _, digest, dirty = apk_digest(archive, expected)
    if digest is None or dirty:
        raise ValueError(f'仍含版本号的条目：{dirty}')
    return digest


if __name__ == '__main__':
    version = os.environ['QSELF_VERSION']
    path = ROOT / f'app/build/outputs/apk/debug/Qself-{version}.apk'
    data = path.read_bytes()
    print(f'{path.name}：入口与许可一致，去号摘要 {check(data, version)}')
    print(f'APK SHA-256 {hashlib.sha256(data).hexdigest()}')
