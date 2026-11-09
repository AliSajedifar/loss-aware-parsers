"""Production/test provenance selection and actual build-input mutation controls."""
from pathlib import Path
import sys
import tempfile
import unittest

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / 'scripts'))
from source_digest import go_provenance, go_production_digest

class SourceDigestTest(unittest.TestCase):
    def test_selection(self):
        with tempfile.TemporaryDirectory() as temp:
            root=Path(temp); (root/'test_support').mkdir()
            for name in ['main.go','main_test.go','go.mod','go.sum','test_support/production.go','generated.go','native.s']:
                (root/name).write_text(name)
            initial=go_provenance(root)
            (root/'main_test.go').write_text('test edit')
            test=go_provenance(root)
            self.assertEqual(initial['production_sha256'],test['production_sha256'])
            self.assertNotEqual(initial['test_sha256'],test['test_sha256'])
            for name in ['main.go','go.mod','go.sum','test_support/production.go','generated.go','native.s']:
                before=go_provenance(root)
                (root/name).write_text('changed '+name)
                after=go_provenance(root)
                self.assertNotEqual(before['production_sha256'],after['production_sha256'],name)
                self.assertEqual(before['test_sha256'],after['test_sha256'],name)
            embedded=go_production_digest(root,extra_inputs=['main_test.go'])
            (root/'main_test.go').write_text('embedded test-named asset edit')
            self.assertNotEqual(embedded,go_production_digest(root,extra_inputs=['main_test.go']))

if __name__=='__main__': unittest.main()
