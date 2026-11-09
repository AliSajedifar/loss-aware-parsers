"""Stage selection and equality gates without running Go or a real subject."""
from argparse import Namespace
import contextlib
import io
import json
from pathlib import Path
import sys
import tempfile
import unittest
from unittest.mock import patch

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'scripts'))
import run_fixture as runner

class FixtureSelectionTest(unittest.TestCase):
    def execute(self, repeat=1, replay=False, envelope=False, mismatch=False, wsl_user="mock"):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp)
            args=Namespace(output_root=root/'out',repeat=repeat,check_reassembly=replay,
                           check_bundle=envelope,distribution='mock',wsl_user=wsl_user)
            stages=[]
            def run(command,**kwargs):
                if command[0] == 'wsl':
                    prefix = ['wsl', '-d', 'mock'] + (['-u', wsl_user] if wsl_user else []) + ['--exec']
                    self.assertEqual(command[:len(prefix)], prefix)
                if 'assemble' in command:
                    native=Path(command[-2]); native.mkdir(parents=True)
                    for name in ['input.json','native.json','validation.json','complete.json']:
                        value={'status':'COMPLETE'}
                        if mismatch and native.name=='java-reassembly' and name=='native.json':value={'mismatch':True}
                        (native/name).write_text(json.dumps(value))
                stages.append(command)
                return 0
            with patch.object(runner,'ROOT',root),patch.object(runner,'verified_build',return_value={'classpath':'verified','source_sha256':runner.digest(root/'assembler/src/main/java')}),patch.object(runner.subprocess,'check_output',return_value='/mock'),patch.object(runner,'run_owned',side_effect=run),contextlib.redirect_stdout(io.StringIO()):
                if mismatch:
                    with self.assertRaisesRegex(RuntimeError,'Java-only reassembly differs: native.json'):
                        runner.run_fixture('positive',args)
                    receipt=json.loads(next((root/'out').glob('positive/attempt-*/execution.json')).read_bytes())
                    self.assertEqual(receipt['status'],'FAILED')
                    return
                receipt=runner.run_fixture('positive',args)
            self.assertTrue(Path(receipt['attempt']).is_dir())
            self.assertEqual(receipt['status'],'PASS')
            return [s['name'] for s in receipt['stages']]

    def test_default_and_explicit_witnesses(self):
        self.assertEqual(self.execute(),['a-extract','a-assemble','a-oracle'])
        self.assertEqual(self.execute(envelope=True),['a-extract','a-assemble','a-validate','a-oracle'])
        self.assertEqual(self.execute(replay=True),['a-extract','a-assemble','a-validate','a-oracle','java-reassembly'])
        self.assertEqual(self.execute(repeat=2,replay=True),['a-extract','a-assemble','a-validate','a-oracle','b-extract','b-assemble','b-oracle','determinism','java-reassembly'])
        self.execute(replay=True,mismatch=True)
        self.assertEqual(self.execute(wsl_user=None),['a-extract','a-assemble','a-oracle'])

if __name__=='__main__': unittest.main()
