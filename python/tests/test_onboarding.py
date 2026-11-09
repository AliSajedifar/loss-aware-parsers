"""Operational capture guards; selected Python files stay inert."""

import base64
import json
from pathlib import Path
import subprocess
import sys
import unittest

from check_support import ROOT, artifact_directory
from m2m_python_parser import common as c


class OnboardingChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.artifacts = artifact_directory(cls.__name__)

    def invoke(self, directory, output, *arguments):
        result = subprocess.run([sys.executable, '-I', '-B', str(ROOT / 'scripts/prepare_capture.py'),
            '--source-root', str(directory), '--repository', 'onboarding-guard-source',
            '--output', str(output), *arguments], cwd=directory, capture_output=True, timeout=30)
        return result

    def test_explicit_capture_preserves_bytes_and_no_clobber(self):
        source = self.artifacts / 'source with spaces'
        source.mkdir()
        raw = b'\xef\xbb\xbf# coding: utf-8\r\ndef caf\xc3\xa9(value):\r\n    return value\r\n'
        selected = 'selected_\u03b4.py'
        (source / selected).write_bytes(raw)
        (source / 'unlisted.py').write_bytes(b'raise RuntimeError("must never run")\n')
        output = self.artifacts / 'capture.json'
        args = ('--file', 'RESOLUTION_ONLY', selected)
        result = self.invoke(source, output, *args)
        self.assertEqual(result.returncode, 0, result.stderr.decode())
        self.assertEqual(json.loads(result.stdout.decode('utf-8'))['files'][0]['path'], selected)
        request = c.strict_json(output.read_bytes())
        self.assertEqual(len(request['files']), 1)
        self.assertEqual(request['files'][0]['role'], 'RESOLUTION_ONLY')
        self.assertEqual(base64.b64decode(request['files'][0]['bytes_base64']), raw)
        saved = output.read_bytes()
        result = self.invoke(source, output, *args)
        self.assertEqual(result.returncode, 1)
        self.assertEqual(output.read_bytes(), saved)
        self.assertEqual((source / selected).read_bytes(), raw)
        package = self.artifacts / 'unicode-package'
        produced = subprocess.run([sys.executable, '-I', '-B', str(ROOT / 'wp1.py'),
            '--input', str(output), '--output', str(package)], capture_output=True, timeout=30)
        self.assertEqual(produced.returncode, 0, produced.stderr.decode())
        self.assertEqual(json.loads(produced.stdout.decode('utf-8'))['outcome'], 'PUBLISHED')
        readback = subprocess.run([sys.executable, '-I', '-B', str(ROOT / 'scripts/read_package.py'),
            '--input', str(package)], capture_output=True, timeout=30)
        self.assertEqual(readback.returncode, 0, readback.stderr.decode())
        result = json.loads(readback.stdout.decode('utf-8'))
        self.assertEqual(result['report']['status'], 'VALID')
        self.assertEqual(result['source_files'][0]['path'], selected)
        self.assertTrue(any(e['name'] == 'caf\u00e9' for e in result['entities']))

    def test_invalid_selections_and_context_fail_without_output(self):
        source = self.artifacts / 'guard-source'
        source.mkdir()
        (source / 'selected.py').write_bytes(b'def selected(): pass\n')
        context = source / 'context.json'
        context.write_text(json.dumps({'roots': ['src'], 'precedence': 'ORDERED', 'unavailable': []}), encoding='utf-8')
        unknown = source / 'unknown.json'
        unknown.write_text(json.dumps({'roots': ['.'], 'precedence': 'ORDERED', 'unavailable': [], 'typo': True}), encoding='utf-8')
        cases = [
            (['--file', 'APPLICATION', '../escape.py'], 'unsafe logical'),
            (['--file', 'TYPO', 'selected.py'], 'invalid source role'),
            (['--file', 'APPLICATION', 'missing.py'], 'FAILED:'),
            (['--file', 'APPLICATION', 'selected.py', '--file', 'TEST', 'Selected.py'], 'colliding'),
            (['--file', 'APPLICATION', 'selected.py', '--provider-context', str(context)], 'outside declared roots'),
            (['--file', 'APPLICATION', 'selected.py', '--provider-context', str(unknown)], 'provider context fields'),
        ]
        for index, (args, message) in enumerate(cases):
            output = self.artifacts / f'invalid-{index}.json'
            with self.subTest(message=message):
                result = self.invoke(source, output, *args)
                self.assertEqual(result.returncode, 1, result.stderr.decode())
                self.assertIn(message, result.stderr.decode())
                self.assertFalse(output.exists())

    def test_link_rejection_precedes_file_open(self):
        # Exercise Windows reparse metadata without requiring link-creation privileges.
        import importlib.util
        import stat
        from types import SimpleNamespace
        from unittest.mock import patch
        spec = importlib.util.spec_from_file_location('prepare_capture', ROOT / 'scripts/prepare_capture.py')
        module = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(module)
        metadata = SimpleNamespace(st_mode=stat.S_IFDIR, st_file_attributes=stat.FILE_ATTRIBUTE_REPARSE_POINT)
        with patch.object(Path, 'lstat', return_value=metadata), patch.object(Path, 'open') as opened:
            with self.assertRaisesRegex(c.CoreError, 'link/reparse point'):
                module.read_regular(self.artifacts / 'linked.py', 100)
            opened.assert_not_called()
