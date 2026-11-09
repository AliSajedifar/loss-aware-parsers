"""Exercise the shipped PowerShell wrapper with a recording Python helper."""
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import unittest

ROOT = Path(__file__).resolve().parents[2]
ENGINES = list(dict.fromkeys(p for name in ('pwsh', 'powershell')
                            if (p := shutil.which(name)))) if os.name == 'nt' else []


@unittest.skipUnless(ENGINES, 'Requires an available Windows PowerShell engine')
class JavaPowerShellTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory(prefix='java wrapper @ [literal] ')
        self.addCleanup(self.temp.cleanup)
        self.root = Path(self.temp.name)
        self.caller = self.root/'unrelated caller @ [cwd]'
        self.caller.mkdir()
        scripts = self.root/'shared repository'/'go'/'scripts'
        scripts.mkdir(parents=True)
        self.wrapper = scripts/'java.ps1'
        shutil.copyfile(ROOT/'scripts/java.ps1', self.wrapper)
        (scripts/'verified_java.py').write_text('''import json, os, sys
print(json.dumps({'argv': sys.argv[1:], 'cwd': os.getcwd(),
                  'deps': os.environ.get('GOPARSER_JAVA_DEPS')}))
print('helper-stderr', file=sys.stderr)
sys.exit(int(os.environ.get('GOPARSER_TEST_EXIT', '0')))
''', encoding='utf-8')
        self.harness = self.root/'invoke.ps1'
        self.harness.write_text(r'''$ErrorActionPreference = 'Stop'
Set-Location -LiteralPath $env:GOPARSER_TEST_CALLER
# A process cwd is not necessarily PowerShell's filesystem location.
[Environment]::CurrentDirectory = $env:GOPARSER_TEST_PROCESS_CWD
$before = (Get-Location).ProviderPath
$envBefore = @(Get-ChildItem Env: | Sort-Object Name | ForEach-Object { $_.Name + '=' + $_.Value })
function python { & $env:GOPARSER_TEST_PYTHON @args }
$request = $env:GOPARSER_TEST_ARGUMENTS | ConvertFrom-Json
$forward = @{ Action = $request.Action }
if ($null -ne $request.Facts) { $forward.Facts = $request.Facts }
if ($null -ne $request.Output) { $forward.Output = $request.Output }
& $env:GOPARSER_TEST_WRAPPER @forward
$code = $LASTEXITCODE
if ((Get-Location).ProviderPath -cne $before) { throw 'Caller location changed' }
$envAfter = @(Get-ChildItem Env: | Sort-Object Name | ForEach-Object { $_.Name + '=' + $_.Value })
if (Compare-Object $envBefore $envAfter) { throw 'Caller environment changed' }
Write-Output ('RETURNED:' + $code)
exit $code
''', encoding='utf-8')

    def invoke(self, engine, request, expected, code=0):
        env = os.environ.copy()
        env.update({'GOPARSER_TEST_CALLER': str(self.caller),
                    'GOPARSER_TEST_PROCESS_CWD': str(self.root),
                    'GOPARSER_TEST_WRAPPER': str(self.wrapper),
                    'GOPARSER_TEST_PYTHON': sys.executable,
                    'GOPARSER_TEST_ARGUMENTS': json.dumps(request),
                    'GOPARSER_TEST_EXIT': str(code),
                    'GOPARSER_JAVA_DEPS': '../deps @ [literal]',
                    'PYTHONDONTWRITEBYTECODE': '1'})
        result = subprocess.run([engine, '-NoProfile', '-NonInteractive', '-File', str(self.harness)],
                                cwd=self.root, env=env, capture_output=True, text=True, timeout=30)
        self.assertEqual(result.returncode, code, result.stdout + result.stderr)
        lines = result.stdout.splitlines()
        record = json.loads(next(line for line in lines if line.startswith('{')))
        self.assertEqual(record['argv'], expected)
        self.assertEqual(Path(record['cwd']), self.caller)
        self.assertEqual(record['deps'], '../deps @ [literal]')
        self.assertIn('RETURNED:'+str(code), lines)
        self.assertIn('helper-stderr', result.stderr)

    def test_literal_paths_and_nonexistent_destination(self):
        absolute = str(self.root/'native @ [absolute]')
        relative = '../native @ [relative]'
        facts = '../facts @ [input]'
        output = '../new parent @ [output]/native'
        cases = [({'Action': 'validate', 'Output': absolute}, ['validate', absolute]),
                 ({'Action': 'validate', 'Output': relative}, ['validate', relative]),
                 ({'Action': 'assemble', 'Facts': facts, 'Output': output}, ['assemble', facts, output])]
        for engine in ENGINES:
            for request, expected in cases:
                with self.subTest(engine=engine, request=request):
                    self.invoke(engine, request, expected)
                    self.assertFalse((self.caller/output).exists())

    def test_build_and_test_without_paths(self):
        for engine in ENGINES:
            for action in ('build', 'test'):
                with self.subTest(engine=engine, action=action):
                    self.invoke(engine, {'Action': action}, [action])

    def test_nonzero_exit_is_preserved(self):
        for engine in ENGINES:
            with self.subTest(engine=engine):
                self.invoke(engine, {'Action': 'validate', 'Output': '../missing @ [input]'},
                            ['validate', '../missing @ [input]'], code=7)


if __name__ == '__main__':
    unittest.main()
