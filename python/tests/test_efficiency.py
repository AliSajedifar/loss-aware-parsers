"""Grouped release-evidence and equivalent-path controls on inert fixtures."""
import base64
import copy
import io
import json
import sys
import subprocess
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from unittest.mock import patch

from m2m_python_parser import common as c, cli, evidence
from check_support import artifact_directory
import check_support as support


class EfficiencyChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.artifacts = artifact_directory(cls.__name__)
        cls.packages, cls.observations = [], []

    def test_lane_bindings_and_impact(self):
        production, checks = evidence.production_binding(), support.check_binding()
        ids = support.declared_ids('parser-default')
        fixtures = support.fixtures()
        result = {'format': 'parser-check-execution-v1', 'scope': 'PARSER_ONLY', 'lane': 'parser-default',
            'selection': 'FULL_LANE', 'declared_ids': ids, 'collected_ids': ids, 'executed_ids': ids,
            'production_before': production, 'production_after': production,
            'checks_before': checks, 'checks_after': checks,
            'fixtures_before': fixtures, 'fixtures_after': fixtures, 'drift': 'NONE',
            'successful': True, 'failures': 0, 'errors': 0, 'skipped': 0, 'outside_scope_modules_loaded': []}
        self.assertEqual(support.require_gate(result, lane='parser-default', required_fixtures=fixtures), 'PASS')
        for field, value, predicate in [
            ('selection', 'FOCUSED', 'focused/wrong-lane'), ('lane', 'parser-release', 'focused/wrong-lane'),
            ('executed_ids', ids[:-1], 'test-ID coverage'), ('checks_after', {}, 'stale suite'),
            ('production_before', {}, 'stale suite'), ('fixtures_after', {}, 'fixture identity'),
            ('skipped', 1, 'failed/incomplete')]:
            with self.subTest(field=field), self.assertRaisesRegex(c.CoreError, predicate):
                support.require_gate(result | {field: value}, lane='parser-default', required_fixtures=fixtures)
        changed_checks = copy.deepcopy(checks); changed_checks['sha256'] = 'changed-test'
        with self.assertRaisesRegex(c.CoreError, 'stale suite'):
            support.require_gate(result, lane='parser-default', required_fixtures=fixtures, checks=changed_checks)
        self.assertEqual(evidence.production_binding(), production)
        self.assertNotIn('affected_production_repeatability', support.impact_actions('tests'))
        self.assertEqual(support.impact_actions('validator'), ['guard_checks', 'revalidate_saved_bytes'])
        self.assertIn('affected_production_repeatability', support.impact_actions('native'))
        self.observations.append({'case': 'focused_stale_wrong_lane_fixture_and_impact_guards', 'reader_status': 'PASS'})

    def test_publication_evidence_reuse_and_corruption(self):
        fixture = json.loads((support.ROOT / 'tests/fixtures/wp1_sources.json').read_bytes())['base']
        request = {'repository': fixture['repository'], 'files': [
            {'path': f['path'], 'role': f['role'], 'bytes_base64': base64.b64encode(f['text'].encode()).decode()}
            for f in fixture['files']]}
        path = self.artifacts / 'input.json'; path.write_bytes(c.canonical(request))
        destination = self.artifacts / 'A'
        with redirect_stdout(io.StringIO()) as output:
            self.assertEqual(cli.main(['--input', str(path), '--output', str(destination)]), 0)
        record = json.loads(output.getvalue())
        binding = record['binding']
        with patch.object(c, 'validate_bundle', wraps=c.validate_bundle) as audits:
            bundle, reused = evidence.reuse_publication(destination, record, binding)
            self.assertEqual(audits.call_count, 0)
            self.assertEqual(reused['assurance'], 'REUSED_EXACT_BYTE_VALIDATION')
            received, current_report = c.read_neutral_package(destination)
            self.assertEqual(audits.call_count, 1)
        current_producer = c.IMPLEMENTATION
        legacy_producer = 'm2m-python-parser-0.4.6-semantic-review-fixes'
        self.assertEqual(received['analysis']['implementation'], current_producer)
        self.assertEqual(current_report['validator']['implementation'], current_producer)
        self.assertEqual(current_report['status'], 'VALID')
        # SYNTHETIC_LEGACY_DESCRIPTOR: receiving-format control, not historical
        # producer evidence. Only this test constructs the legacy report shape.
        preserved = json.loads((support.ROOT / 'tests/fixtures/wp048_legacy_packages_sources.json').read_bytes())
        legacy_blobs = None
        for item in preserved['packages']:
            blobs = {name: base64.b64decode(row['base64']) for name, row in item['members'].items()}
            self.assertTrue(all(c.digest(blobs[name]) == row['sha256'] for name, row in item['members'].items()))
            received_old, report_old = c.read_neutral_members(blobs)
            self.assertEqual(report_old['status'], 'VALID')
            self.assertEqual(report_old['validator']['implementation'], current_producer)
            self.assertNotEqual(received_old['analysis']['implementation'], current_producer)
            if received_old['analysis']['implementation'] == legacy_producer:
                legacy_blobs = blobs
        self.assertIsNotNone(legacy_blobs)
        legacy_raw = legacy_blobs['semantic-bundle.json']
        legacy = c.strict_json(legacy_raw)
        legacy_package = self.artifacts / 'SYNTHETIC_LEGACY_DESCRIPTOR'
        legacy_package.mkdir()
        for name, raw in legacy_blobs.items():
            (legacy_package / name).write_bytes(raw)
        legacy_received, legacy_current_report = c.read_neutral_package(legacy_package)
        self.assertEqual(legacy_received['analysis']['implementation'], legacy_producer)
        self.assertEqual(legacy_current_report['validator']['implementation'], current_producer)
        self.assertEqual(legacy_current_report['producer_descriptor'], '046-native-facts')
        self.assertEqual(legacy_current_report['status'], 'VALID')
        refused = self.artifacts / 'legacy-refusal-no-parent' / 'not-published'
        before_entries = set(self.artifacts.iterdir())
        with patch.object(cli.tempfile, 'mkdtemp', side_effect=AssertionError('legacy publication reached staging')) as staging:
            with self.assertRaises(c.CoreError) as rejection:
                cli.publish(legacy, refused, None, allow_degraded=True)
            self.assertEqual(str(rejection.exception), 'publication requires current producer descriptor: ' + current_producer)
            staging.assert_not_called()
        self.assertFalse(refused.exists())
        self.assertFalse(refused.parent.exists())
        self.assertEqual(set(self.artifacts.iterdir()), before_entries)
        self.assertEqual(c.canonical(legacy), legacy_raw)
        self.assertEqual({name: (legacy_package / name).read_bytes() for name in c.MEMBERS}, legacy_blobs)
        self.observations.append({'case': 'R047-W01_CURRENT_PUBLICATION_LEGACY_REFUSAL_AND_SYNTHETIC_LEGACY_RECEIVING',
                                  'reader_status': 'PASS'})
        for key in ['request_sha256', 'expectations_sha256', 'production']:
            wrong = copy.deepcopy(binding); wrong[key] = 'wrong'
            with self.assertRaisesRegex(c.CoreError, 'binding mismatch'):
                evidence.reuse_publication(destination, record, wrong)
        wrong = copy.deepcopy(record); wrong['publication']['validator']['implementation'] = 'stale'
        with self.assertRaisesRegex(c.CoreError, 'incompatible publication proof'):
            evidence.reuse_publication(destination, wrong, binding)
        old_proof = copy.deepcopy(record)
        old_proof['binding']['production']['sha256'] = 'historical-source-binding'
        old_proof['production_after'] = old_proof['binding']['production']
        with self.assertRaisesRegex(c.CoreError, 'source drift or stale production'):
            evidence.reuse_publication(destination, old_proof, old_proof['binding'])
        with self.assertRaisesRegex(c.CoreError, 'successful publication'):
            evidence.reuse_publication(destination, {'status': 'VALID'}, binding)
        # A self-consistent replacement envelope still cannot reuse the audit.
        report_path = destination / 'validation-report.json'
        report = c.strict_json(report_path.read_bytes()); report['counts']['calls'] += 1
        report_path.write_bytes(c.canonical(report))
        manifest_path = destination / 'manifest.json'
        manifest = c.strict_json(manifest_path.read_bytes())
        for row in manifest['artifacts']:
            raw = (destination / row['name']).read_bytes()
            row.update(sha256=c.digest(raw), byte_length=len(raw))
        manifest_path.write_bytes(c.canonical(manifest))
        with self.assertRaisesRegex(c.CoreError, 'stale exact-byte'):
            evidence.reuse_publication(destination, record, binding)
        self.observations.append({'case': 'same_owner_reuse_current_bytes_and_public_reader_audit', 'reader_status': 'PASS'})

    def test_publication_receipt_preconditions(self):
        from m2m_python_parser.native import analyze
        bundle, expected = analyze('receipt-closeout', [('app.py', 'APPLICATION', b'def run(): pass\nrun()\n')])
        ordinary = cli.publish(bundle, self.artifacts / 'receipt-ordinary-none', None)
        self.assertEqual(c.read_neutral_package(ordinary)[1]['status'], 'VALID')
        receipt = {}
        selected = cli.publish(bundle, self.artifacts / 'receipt-supplied', expected, _receipt=receipt)
        _, report = c.read_neutral_package(selected, expected)
        self.assertEqual(receipt, dict(status='SERIALIZED_AUDIT_AND_FINAL_ENVELOPE_PASS', validator=report['validator'],
            report=report, capacity=c.capacity_config().record(), expectations_sha256=evidence.expectation_digest(expected),
            members=evidence.member_records(c._package_blobs(selected))))
        class InvalidSink(dict):
            def update(self, *args, **kwargs):
                raise AssertionError('sink must never run')
        for label, census, sink in [('none', None, {}), ('invalid-sink', expected, InvalidSink()),
                                   ('missing-inputs', {}, {}), ('invalid-ingredient', expected | {'invalid': None}, {})]:
            destination = self.artifacts / ('receipt-refused-' + label) / 'final'
            with self.subTest(label=label), patch.object(cli.tempfile, 'mkdtemp', side_effect=AssertionError('staging reached')):
                with self.assertRaisesRegex(c.CoreError, 'receipt requires|unsupported expectation ingredient'):
                    cli.publish(bundle, destination, census, _receipt=sink)
            self.assertFalse(destination.parent.exists())
            self.assertFalse(destination.exists())
            self.assertEqual(sink, {})
        self.observations.append({'case':'F01_PRECONDITION_BEFORE_PARENT_STAGE_PROMOTION_AND_EXACT_SUCCESS_RECEIPT','reader_status':'PASS'})

    def test_reader_guards_and_identity_lifecycle(self):
        from m2m_python_parser.native import analyze
        import jsonschema
        bundle, expected = analyze('guarded-reader', [('app.py', 'APPLICATION', b'def run(): pass\nrun()\n')])
        raw = c.canonical(bundle)
        bad = copy.deepcopy(bundle)
        bad['invocation_sites'][0]['site'] = dict(bad['invocation_sites'][0]['site'], text='different')
        with self.assertRaisesRegex(c.CoreError, 'conflicting source site'):
            c.read_neutral(c.canonical(bad), expected)
        bad = copy.deepcopy(bundle); bad['analysis']['implementation'] = 'm2m-python-parser-0.4.99'
        with self.assertRaisesRegex(c.CoreError, 'common schema'):
            c.read_neutral(c.canonical(bad))
        with self.assertRaisesRegex(c.CoreError, 'canonical'):
            c.read_neutral(raw + b'\n')
        for value in ({'x': None}, {'x': 1.25}, {'x': 2**54}, {'x': '\ud800'}):
            with self.assertRaises(c.CoreError):
                c.canonical(value)
        c.clear_identity_caches()
        with patch.object(c, 'canonical', wraps=c.canonical) as encoder:
            first = c.validator_identity(); second = c.validator_identity()
            self.assertEqual(sum(call.args[0] is c.SCHEMA for call in encoder.call_args_list), 1)
        first['runtime']['build'] = 'caller-mutation'
        self.assertEqual(c.validator_identity(), second)
        replacement = copy.deepcopy(c.SCHEMA)
        replacement['properties']['analysis']['properties']['repository']['maxLength'] = 1
        with patch.object(c, 'SCHEMA', replacement):
            self.assertNotEqual(c.validator_identity()['schema_sha256'], second['schema_sha256'])
            with self.assertRaisesRegex(c.CoreError, 'common schema'):
                c.read_neutral(raw)
            replacement['properties']['analysis']['properties']['repository']['maxLength'] = 100
            changed = c.validator_identity()
            self.assertNotEqual(changed['schema_sha256'], second['schema_sha256'])
            c.read_neutral(raw, expected)
        self.assertEqual(c.validator_identity(), second)
        original_class = jsonschema.Draft202012Validator
        token = c._validation_token()
        class Replacement:
            check_schema = original_class.check_schema
            iter_errors = original_class.iter_errors
            def __new__(cls, schema):
                return original_class(schema)
        Replacement.__name__ = original_class.__name__
        with patch.object(jsonschema, 'Draft202012Validator', Replacement):
            self.assertNotEqual(c._validation_token(), token)
            c.read_neutral(raw, expected)
        verifier = cli._verify_staged_publication
        altered = copy.deepcopy(c.SCHEMA)
        def replace_schema(*args):
            blobs = verifier(*args)
            c.SCHEMA = altered
            return blobs
        original_schema = c.SCHEMA
        try:
            with patch.object(cli, '_verify_staged_publication', replace_schema), self.assertRaisesRegex(c.CoreError, 'object identity'):
                cli.publish(bundle, self.artifacts / 'schema-replaced-not-final', expected)
        finally:
            c.SCHEMA = original_schema
            c.clear_identity_caches()
        self.assertFalse((self.artifacts / 'schema-replaced-not-final').exists())
        self.observations.append({'case': 'conflicting_site_schema_class_mutation_and_private_guard_controls', 'reader_status': 'PASS'})

    def test_debug_and_fresh_process_semantic_witness(self):
        from real_input_support import recorded
        fixture = json.loads((support.ROOT / 'tests/fixtures/wp3_sources.json').read_bytes())
        request = {'repository': fixture['repository'], 'files': [
            {'path': f['path'], 'role': f['role'], 'bytes_base64': base64.b64encode(f['text'].encode()).decode()}
            for f in fixture['files']]}
        path = self.artifacts / 'multi-file-input.json'; path.write_bytes(c.canonical(request))
        def execute(label, flags):
            destination = self.artifacts / label
            result, command = recorded([sys.executable, '-I', '-B', str(support.ROOT / 'wp1.py'),
                '--input', str(path), '--output', str(destination), '--allow-degraded', *flags], self.artifacts, label)
            self.assertEqual(result.returncode, 0, result.stderr.decode())
            return destination, c.strict_json(result.stdout)
        package, publication = execute('multi-A', [])
        witness_path, witness = execute('multi-B.json', ['--semantic-witness'])
        self.assertEqual(evidence.compare_witness(publication, witness)['claim'], 'SEMANTIC_BYTE_REPEATABILITY')
        bundle, fresh = c.read_neutral_package(package)
        self.assertEqual(fresh['independent_source_census'], 'NOT_SUPPLIED')
        fact = bundle['relations'][0]['id']
        debug_path, debug = execute('debug.json', ['--debug-analyze', '--fact-id', fact, '--summary-limit', '1'])
        self.assertEqual(debug['semantic'], witness['semantic'])
        self.assertEqual([r['id'] for r in debug['facts']], [fact])
        for output in (witness_path, debug_path):
            with self.assertRaisesRegex(c.CoreError, 'package directory'):
                c.read_neutral_package(output)
            with self.assertRaisesRegex(c.CoreError, 'common schema'):
                c.read_neutral(output.read_bytes())
        with self.assertRaisesRegex(c.CoreError, 'non-deliverable B'):
            evidence.compare_witness(publication, debug)
        for field in ('request_sha256', 'production', 'expectations_sha256', 'capacity', 'inputs'):
            bad = copy.deepcopy(witness); bad['binding'][field] = 'wrong'
            with self.subTest(field=field), self.assertRaisesRegex(c.CoreError, 'input/build/expectation mismatch'):
                evidence.compare_witness(publication, bad)
        bad = copy.deepcopy(witness); bad['semantic']['sha256'] = 'wrong'
        with self.assertRaisesRegex(c.CoreError, 'semantic bytes mismatch'):
            evidence.compare_witness(publication, bad)
        request['files'][0]['bytes_base64'] = base64.b64encode(b'# changed pinned bytes\n' + base64.b64decode(request['files'][0]['bytes_base64'])).decode()
        path.write_bytes(c.canonical(request))
        _, changed = execute('changed-B.json', ['--semantic-witness'])
        with self.assertRaisesRegex(c.CoreError, 'input/build/expectation mismatch'):
            evidence.compare_witness(publication, changed)
        self.observations.append({'case': 'fresh_process_A_B_semantic_bytes_debug_rejection_changed_input', 'reader_status': 'PASS',
                                 'counts': fresh['counts']})

    def test_runner_selection_and_archive_stream(self):
        from archive_support import verify_archive, profile
        from zipfile import ZipFile
        runner = [sys.executable, '-I', '-B', str(support.ROOT / 'run_wp1_checks.py')]
        for flags, message in [(['unknown.Class.test_bad'], 'unknown or duplicate'),
                               (['--real-sample-manifest', str(self.artifacts / 'missing.json')], 'BLOCKED'),
                               (['--lane', 'parser-release'], 'not included'),
                               (['--historical-mixed'], 'not included')]:
            result = subprocess.run(runner + flags, capture_output=True, timeout=30)
            self.assertEqual(result.returncode, 2)
            self.assertIn(message, result.stderr.decode())
        scratch = self.artifacts / 'nested-focused'
        result = subprocess.run(runner + ['--scratch-root', str(scratch),
            'test_wp1_core.CoreChecks.test_separate_direct_submodule_route'], capture_output=True, timeout=30)
        self.assertEqual(result.returncode, 0, result.stderr.decode())
        focused = json.loads((scratch / 'check-results.json').read_bytes())
        self.assertEqual(focused['loaded_test_modules'], ['test_wp1_core'])
        self.assertEqual(focused['saved_source_check'], 'NOT_COLLECTED')
        with self.assertRaisesRegex(c.CoreError, 'focused/wrong-lane'):
            support.require_gate(focused, lane='parser-default', required_fixtures=support.fixtures())
        from m2m_python_parser.native import analyze
        summary_bundle, _ = analyze('summary-control', [('app.py', 'APPLICATION', b'def f(): pass\nf()\n')])
        self.assertEqual(profile(summary_bundle)['coverage']['calls'], 1)
        archive = self.artifacts / 'transport.zip'
        with ZipFile(archive, 'x') as z:
            z.writestr('source/example.txt', b'exact bytes')
        expected = {'source/example.txt': {'sha256': c.digest(b'exact bytes'), 'byte_length': 11}}
        receipt = verify_archive(archive, expected)
        self.assertEqual(receipt['member_count'], 1)
        with self.assertRaisesRegex(c.CoreError, 'digest/length'):
            verify_archive(archive, {'source/example.txt': {'sha256': 'wrong', 'byte_length': 11}})
        unsafe = self.artifacts / 'unsafe.zip'
        with ZipFile(unsafe, 'x') as z:
            z.writestr('../escape', b'x')
        with self.assertRaisesRegex(c.CoreError, 'unsafe archive'):
            verify_archive(unsafe, {'../escape': {'sha256': c.digest(b'x'), 'byte_length': 1}})
        self.observations.append({'case': 'early_allowlist_missing_fixture_and_single_stream_archive', 'reader_status': 'PASS'})
