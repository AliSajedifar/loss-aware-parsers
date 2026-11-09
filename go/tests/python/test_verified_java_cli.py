"""Setup errors and CLI help must remain useful before a build is available."""
import contextlib
import io
import os
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[2]/'scripts'))
import verified_java as java


class JavaSetupTest(unittest.TestCase):
    def test_missing_dependency_override_identifies_preparation(self):
        with tempfile.TemporaryDirectory() as temp:
            with patch.dict(os.environ, {'GOPARSER_JAVA_DEPS': temp}), \
                 self.assertRaisesRegex(RuntimeError, 'dependency:copy-dependencies') as error:
                java.verified_build()
            self.assertIn(str(Path(temp)/java.JARS[0]), str(error.exception))

    def test_help_does_not_build(self):
        with patch.object(java, 'verified_build') as build, \
             contextlib.redirect_stdout(io.StringIO()), self.assertRaises(SystemExit) as error:
            java.main(['--help'])
        self.assertEqual(error.exception.code, 0)
        build.assert_not_called()

    def test_missing_or_wrong_java_has_setup_error(self):
        with patch.object(java.subprocess, 'check_output', side_effect=FileNotFoundError), \
             self.assertRaisesRegex(RuntimeError, 'Install JDK 21'):
            java.check_java()
        with patch.object(java.subprocess, 'check_output', return_value='openjdk version "25.0.1"'), \
             self.assertRaisesRegex(RuntimeError, 'Java 21 runtime required'):
            java.check_java()


if __name__ == '__main__':
    unittest.main()
