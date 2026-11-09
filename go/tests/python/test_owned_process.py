"""Both retained WSL launchers and direct-exec launchers retain supervision."""
import io
from pathlib import Path
import sys
import unittest
from unittest.mock import Mock, patch

sys.path.insert(0, str(Path(__file__).resolve().parents[2]/'scripts'))
import owned_process


class OwnedWslTest(unittest.TestCase):
    def test_shell_and_direct_exec_prefix_preserve_arguments(self):
        for separator in ('--', '--exec'):
            with self.subTest(separator=separator):
                prefix = ['wsl', '-d', 'chosen', '-u', 'account', separator]
                payload = ['bash', '/source with spaces/extract.sh', 'a;b', '--exec']
                child = Mock()
                child.pid = 123
                child.wait.return_value = 0
                with patch.object(owned_process.subprocess, 'check_output', return_value='/parser/scripts/owned_process.py\n') as convert, \
                     patch.object(owned_process.subprocess, 'Popen', return_value=child) as launch:
                    code = owned_process.run_owned(prefix+payload, timeout=9, cwd=Path.cwd(), stdout=io.BytesIO())
                self.assertEqual(code, 0)
                self.assertEqual(convert.call_args.args[0][:len(prefix)], prefix)
                self.assertEqual(launch.call_args.args[0], prefix+['python3', '/parser/scripts/owned_process.py', '--linux', '9', *payload])
                child.wait.assert_called_once_with(timeout=24)


if __name__ == '__main__':
    unittest.main()
