"""Generic intake, status propagation and path forwarding without research inputs."""
import contextlib
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[2]/'scripts'))
import run_project as runner


class ProjectRunnerTest(unittest.TestCase):
    def test_status_and_argument_forwarding(self):
        for outcome, expected in [('COMPLETE', 0), ('PARTIAL', 3), ('UNKNOWN', 1),
                                  ('invalid', 1), ('timeout', 124), ('failure', 7), ('missing', 1)]:
            with self.subTest(outcome=outcome), tempfile.TemporaryDirectory() as temp:
                root = Path(temp)
                module = root/'user source/backend'
                module.mkdir(parents=True)
                (module/'go.mod').write_text('module example.invalid/independent\n')
                roles = root/'roles with spaces.json'
                roles.write_text('[]')
                output = root/'new output'
                commands = []

                def run(command, **kwargs):
                    commands.append(command)
                    if len(commands) == 1:
                        return 124 if outcome == 'timeout' else 7 if outcome == 'failure' else 0
                    if outcome != 'missing':
                        native = output/'native'
                        native.mkdir()
                        (native/'complete.json').write_text(json.dumps({'status': 'COMPLETE', 'semantic_status': outcome}))
                        (native/'validation.json').write_text(json.dumps({'status': 'INVALID' if outcome == 'invalid' else 'VALID'}))
                    return 0

                args = [str(module), str(output), '--repository-root', str(module.parent), '--repository', 'local:harbor',
                    '--revision', 'working-copy-v1', '--roles', str(roles), '--cgo', '--distribution', 'chosen-distro',
                    '--wsl-user', 'chosen-user', '--go-root', '/opt/go sdk', '--go-mod-cache', '/tmp/locked modules',
                    '--java-heap', '512m', '--timeout', '19']
                with patch.object(runner, 'ROOT', root/'parser'), patch.object(runner, 'check_java'), \
                     patch.object(runner, 'verified_build', return_value={'classpath': 'verified', 'source_sha256': 'a'*64}), \
                     patch.object(runner.subprocess, 'check_output', side_effect=lambda command, **kw: '/mapped/'+Path(command[-1]).name), \
                     patch.object(runner, 'run_owned', side_effect=run), \
                     contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
                    code = runner.main(args)
                self.assertEqual(code, expected)
                receipt = json.loads((output/'execution.json').read_bytes())
                self.assertEqual(receipt['orchestration_exit'], expected)
                self.assertEqual(len(commands), 1 if outcome in ('timeout', 'failure') else 2)
                self.assertEqual(commands[0][:6], ['wsl', '-d', 'chosen-distro', '-u', 'chosen-user', '--exec'])
                self.assertIn('GOPARSER_GOROOT=/opt/go sdk', commands[0])
                self.assertIn('GOMODCACHE=/tmp/locked modules', commands[0])
                self.assertIn('/mapped/roles with spaces.json', commands[0])
                self.assertIn('-cgo=true', commands[0])
                if len(commands) == 2:
                    self.assertEqual(commands[1][1], '-Xmx512m')

    def test_rejects_existing_output_and_inventory_overlap_before_execution(self):
        with tempfile.TemporaryDirectory() as temp:
            root = Path(temp)
            module = root/'source'
            module.mkdir()
            (module/'go.mod').write_text('module example.invalid/independent\n')
            existing = root/'existing'
            existing.mkdir()
            for output in (existing, module/'nested-output', root):
                with self.subTest(output=output), patch.object(runner, 'verified_build') as build, \
                     contextlib.redirect_stderr(io.StringIO()), self.assertRaises(SystemExit) as error:
                    runner.main([str(module), str(output), '--repository', 'local:test', '--revision', 'snapshot'])
                self.assertEqual(error.exception.code, 2)
                build.assert_not_called()


if __name__ == '__main__':
    unittest.main()
