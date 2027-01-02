#!/usr/bin/env python3
"""核对实际使用的着色器及来源清单，通过 check-shaders.sh 在 CPU 上编译。"""
import hashlib
import json
import re
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]


def shaders(source: str, expected: dict[str, str]) -> dict[str, str]:
    names = set(re.findall(r'\bRuntimeShader\(\s*(\w+)\s*\)', source))
    if not names or names != expected.keys():
        raise ValueError(f'着色器调用与清单不一致：{sorted(names ^ expected.keys())}')
    constants = dict(re.findall(r'private const val (\w+) = """(.*?)"""', source, re.S))
    result = {}
    for name, checksum in expected.items():
        value = re.sub(r'\$(\w+)', lambda match: constants[match[1]], constants[name])
        if '$' in value:
            raise ValueError(f'未展开常量: {name}')
        if hashlib.sha256(value.encode()).hexdigest() != checksum:
            raise ValueError(f'着色器内容与清单不一致：{name}')
        result[name] = value
    return result


def verified_shaders():
    source = (ROOT / 'app/src/main/kotlin/sumicya/qself/KernelBar.kt').read_text(encoding='utf-8')
    manifest = json.loads((ROOT / 'tools/ksu-shaders.json').read_bytes())
    notice = (ROOT / 'third_party/NOTICE.md').read_text(encoding='utf-8')
    for key in ('kernelsu_ref', 'miuix_ref'):
        if f'`{manifest[key]}`' not in notice:
            raise ValueError(f'许可说明与着色器清单版本不一致：{key}')
    return shaders(source, manifest['expanded_shader_sha256'])


if __name__ == '__main__':
    import skia
    checked = verified_shaders()
    for name, shader in checked.items():
        if skia.RuntimeEffect.MakeForShader(shader) is None:
            raise RuntimeError(f'着色器编译失败：{name}')
        print(f'Skia {skia.__version__}: {name} 编译通过（非设备验证）')

    print(f'::notice title=着色器编译::Skia {skia.__version__} CPU 编译通过 {len(checked)} 份，Android GPU 待真机验证。')
