# SPDX-License-Identifier: GPL-3.0-or-later
"""APK 验收与去号共用的 Android 二进制清单读取器。"""
import struct
from dataclasses import dataclass

ANDROID_NS = 'http://schemas.android.com/apk/res/android'
VERSION_IDS = {0x0101021B: 'versionCode', 0x0101021C: 'versionName'}
NO_INDEX = 0xFFFFFFFF


@dataclass(frozen=True)
class Manifest:
    version_name: str
    version_code: int
    normalized: bytes


def _pool(chunk: bytes, header: int) -> list[str]:
    count, styles, flags, start, style_start = struct.unpack_from('<IIIII', chunk, 8)
    end = style_start or len(chunk)
    if header < 28 or not header + 4 * (count + styles) <= start <= end <= len(chunk):
        raise ValueError('字符串池范围非法')
    utf8 = bool(flags & 0x100)
    unit = 1 if utf8 else 2
    result = []
    for index in range(count):
        pos = start + struct.unpack_from('<I', chunk, header + 4 * index)[0]
        if utf8:
            pos += 2 if chunk[pos] & 0x80 else 1  # UTF-16 长度在字节长度之前
        length = struct.unpack_from('<B' if utf8 else '<H', chunk, pos)[0]
        pos += unit
        flag = 1 << (8 * unit - 1)
        if length & flag:
            low = struct.unpack_from('<B' if utf8 else '<H', chunk, pos)[0]
            length = (length ^ flag) << (8 * unit) | low
            pos += unit
        stop = pos + length * unit
        if stop + unit > end or any(chunk[stop:stop + unit]):
            raise ValueError('字符串越界或缺终止符')
        result.append(chunk[pos:stop].decode('utf-8' if utf8 else 'utf-16le'))
    return result


def _chunks(data: bytes):
    if struct.unpack_from('<HHI', data) != (3, 8, len(data)):
        raise ValueError('AXML 文件头或总长度错误')
    pos = 8
    while pos < len(data):
        kind, header, size = struct.unpack_from('<HHI', data, pos)
        if not 8 <= header <= size <= len(data) - pos:
            raise ValueError(f'AXML 块长度错误：offset={pos}')
        yield kind, header, data[pos:pos + size]
        pos += size


def read_manifest(data: bytes) -> Manifest:
    """将二进制结构和字符串索引错误统一报告给调用者。"""
    try:
        return _decode_manifest(data)
    except (IndexError, struct.error) as exc:
        raise ValueError(f'清单结构或索引越界：{exc}') from exc


def _decode_manifest(data: bytes) -> Manifest:
    """保留旧摘要的逐行格式。仅根元素的 Android 版本属性参与去号。"""
    strings, stack, lines = [], [], []
    ids = None
    versions = {}
    for kind, header, chunk in _chunks(data):
        if kind == 1:
            if strings or lines:
                raise ValueError('字符串池重复或出现过晚')
            strings = _pool(chunk, header)
        elif kind == 0x0180:
            if ids is not None or lines or not strings or len(chunk) - header > 4 * len(strings):
                raise ValueError('资源映射顺序或范围错误')
            ids = struct.unpack(f'<{(len(chunk) - header) // 4}I', chunk[header:])
        elif kind in (0x0102, 0x0103):
            if header < 16:
                raise ValueError('元素头长度错误')
            name = strings[struct.unpack_from('<I', chunk, header + 4)[0]]
            if kind == 0x0103:
                if not stack or stack.pop() != name:
                    raise ValueError('元素闭合错误')
                lines.append(f'</{name}')
                continue
            if not stack and (lines or name != 'manifest'):
                raise ValueError('根元素必须是唯一的 manifest')
            stack.append(name)
            lines.append(f'<{name}')
            start, stride, count = struct.unpack_from('<HHH', chunk, header + 8)
            if start < 20 or stride < 20 or header + start + stride * count > len(chunk):
                raise ValueError('AXML 属性范围非法')
            for i in range(count):
                pos = header + start + stride * i
                ns, key, _, size, _, typ, raw = struct.unpack_from('<IIIHBBI', chunk, pos)
                if size != 8:
                    raise ValueError('非法 typed value')
                uri = '' if ns == NO_INDEX else strings[ns]
                attr = strings[key]
                rid = ids[key] if ids and key < len(ids) else 0
                resource = VERSION_IDS.get(rid)
                is_version = uri == ANDROID_NS and attr in ('versionName', 'versionCode', 'versionCodeMajor')
                if len(stack) == 1 and (resource or is_version):
                    if attr in versions or not is_version or (rid and attr != 'versionCodeMajor' and resource != attr):
                        raise ValueError('版本属性重复或资源 ID 冲突')
                    if attr == 'versionName' and typ == 3:
                        versions[attr] = strings[raw]
                    elif attr != 'versionName' and typ in (0x10, 0x11):
                        versions[attr] = raw
                    else:
                        raise ValueError(f'{attr} 类型错误')
                    continue
                value = strings[raw] if typ == 3 else f'0x{typ:02x}:{raw:x}'
                lines.append(f'@{uri}|{attr}|{value}')
    if stack or not versions.get('versionName') or 'versionCode' not in versions:
        raise ValueError('清单未闭合或版本不完整')
    if versions.get('versionCodeMajor', 0) or not 1 <= versions['versionCode'] <= 2_100_000_000:
        raise ValueError('版本号超出构建允许范围')
    return Manifest(versions['versionName'], versions['versionCode'], '\n'.join(lines).encode())
