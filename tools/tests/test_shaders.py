# SPDX-License-Identifier: GPL-3.0-or-later
import hashlib
from pathlib import Path
import sys
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from check_kernel_shaders import shaders, verified_shaders


class ShaderChecks(unittest.TestCase):
    def test_compared_against_manifest_without_skia(self):
        self.assertEqual(4, len(verified_shaders()))

    def test_shared_code_is_part_of_the_digest(self):
        source = '''private const val PART = """ab"""
        private const val MAIN = """$PART!"""
        val value = RuntimeShader(MAIN)'''
        expected = {'MAIN': hashlib.sha256(b'ab!').hexdigest()}
        self.assertEqual({'MAIN': 'ab!'}, shaders(source, expected))
        with self.assertRaisesRegex(ValueError, '内容与清单不一致'):
            shaders(source.replace('ab', 'cd'), expected)
        with self.assertRaisesRegex(ValueError, '调用与清单不一致'):
            shaders(source + '\nRuntimeShader(OTHER)', expected)
