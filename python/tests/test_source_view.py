"""Bounded source-view controls on generic inert source, never benchmark answers."""
import base64
import copy
import json
import subprocess
import sys
import unittest
from pathlib import Path
from unittest.mock import patch

from m2m_python_parser import common as c, cli, evidence, native
from check_support import ROOT, artifact_directory


def view(raw, parts, path='sample.py'):
    exclusions = []
    for text, kind in parts:
        needle = text.encode() if isinstance(text, str) else text
        start = raw.index(needle)
        exclusions.append(dict(span=[start, start + len(needle)], kind=kind, rule='fixture-boundary',
                               reason='Generic excluded syntax control'))
    return c.source_view() | {'authorities': [{'path': 'scope.json', 'sha256': c.digest(b'generic scope'), 'byte_length': 13}],
        'files': [{'path': path, 'sha256': c.digest(raw), 'byte_length': len(raw),
                   'exclusions': sorted(exclusions, key=lambda r: r['span'])}]}


def run(raw, selection=None, extra=()):
    return native.analyze('generic-source-view', [('sample.py', 'APPLICATION', raw), *extra], source_view=selection)


class SourceViewChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.artifacts = artifact_directory(cls.__name__)
        cls.packages, cls.observations = [], []

    def test_whole_file_and_holes_original_coordinates(self):
        raw = (b'\xef\xbb\xbfdef action():\r\n    pass\r\n\r\nclass Helper:\r\n    pass\r\n\r\n'
               b'def outer():\r\n    action()\r\n    @decorate(action())\r\n'
               b'    def hidden(value=action()):\r\n        action()\r\n'
               b'    action()\r\n    return "caf\xc3\xa9"\r\n')
        whole, whole_expected = run(raw)
        empty, _ = run(raw, {})
        self.assertEqual(whole, empty)
        cut = b'@decorate(action())\r\n    def hidden(value=action()):\r\n        action()'
        selection = view(raw, [(cut, 'DEFINITION')])
        selected, expected = run(raw, selection)
        _, report = c.read_neutral(c.canonical(selected), expected)
        self.assertEqual(report['independent_source_census'], 'PASS')
        names = {e['name'] for e in selected['entities']}
        self.assertIn('Helper', names)
        self.assertNotIn('hidden', names)
        self.assertNotIn('value', names)
        self.assertEqual(len(selected['invocation_sites']), 2)
        whole_entities = {e['id']: e for e in whole['entities']}
        for e in selected['entities']:
            self.assertEqual(e, whole_entities[e['id']])
        self.assertEqual(base64.b64decode(selected['source_files'][0]['bytes_base64']), raw)
        outer = next(e for e in selected['entities'] if e['name'] == 'outer')
        for call in selected['invocation_sites']:
            s = call['site']
            self.assertEqual(s['owner_id'], outer['id'])
            self.assertEqual(s['evaluation_owner_id'], outer['id'])
            self.assertEqual(raw[slice(*s['span'])], b'action()')
        ranges = [r['span'] for r in selection['files'][0]['exclusions']]
        self.assertEqual(len(c.admitted_segments(outer['span'], ranges)), 2)
        self.assertNotEqual(whole['analysis']['context_id'], selected['analysis']['context_id'])
        with self.assertRaisesRegex(c.CoreError, 'interpretation'):
            c.read_neutral(c.canonical(selected), whole_expected)
        # Nullable AST list entries (keyword-only defaults, dictionary unpack)
        # survive selection elsewhere; no source or default position rewriting.
        raw = b'def keep(*, required, optional=1):\n    return {**mapping}\nremoved = 0\n'
        b, ex = run(raw, view(raw, [('removed = 0', 'STATEMENT')]))
        c.read_neutral(c.canonical(b), ex)
        from m2m_python_parser.intake import capture
        from m2m_python_parser.source_view import apply
        sources = capture('nullable', [('sample.py', 'APPLICATION', raw)])
        apply(sources, view(raw, [('removed = 0', 'STATEMENT')]))
        self.assertIsNone(sources[0].tree.body[0].args.kw_defaults[0])
        self.assertIsNone(sources[0].tree.body[0].body[0].value.keys[0])
        raw = b'@(\n    decorate()\n)\ndef removed():\n    pass'
        b, ex = run(raw, view(raw, [(raw, 'DEFINITION')]))
        c.read_neutral(c.canonical(b), ex)
        self.assertEqual([e['kind'] for e in b['entities']], ['MODULE'])
        self.assertEqual(b['invocation_sites'], [])
        self.observations.append({'case': 'default_raw_coordinates_decorators_siblings', 'counts': report['counts']})

    def test_omitted_bindings_and_effects_preserve_uncertainty(self):
        for omitted, kind in [
            ('alias = missing()', 'STATEMENT'), ('del alias', 'STATEMENT'),
            ('from withheld import alias', 'STATEMENT'), ('def alias():\n    pass', 'DEFINITION'),
            ('exec("no execution")', 'STATEMENT')]:
            with self.subTest(omitted=omitted):
                raw = ('def target():\n    pass\nalias = target\n' + omitted + '\nalias()\n').encode()
                b, ex = run(raw, view(raw, [(omitted, kind)]))
                _, r = c.read_neutral(c.canonical(b), ex)
                call = next(r for r in b['relations'] if r['question'] == 'CALLABLE_DECLARATION')
                target = next(e for e in b['entities'] if e['name'] == 'target')
                self.assertTrue(call['unknown_remainder'])
                self.assertIn(target['id'], {ref['id'] for ref in call['candidates']})
                self.assertIn('CONTENT_BOUNDARY', call['cause'])
                self.assertEqual(len(b['invocation_sites']), 1)
        raw = b'def target():\n    pass\ndef outer():\n    target()\n    target = 1\n    target()\n'
        b, ex = run(raw, view(raw, [('target = 1', 'STATEMENT')]))
        self.assertTrue(all(r['unknown_remainder'] and not r['candidates'] for r in b['relations']))
        raw = b'def target():\n    pass\ndef removed():\n    exec("ignored")\ntarget()\n'
        b, ex = run(raw, view(raw, [('def removed():\n    exec("ignored")', 'DEFINITION')]))
        self.assertEqual(b['relations'][0]['status'], 'RESOLVED_LOCAL')
        self.assertNotIn('CONTENT_BOUNDARY_OPAQUE_EFFECT', b['relations'][0]['cause'])
        # A class's textual-order shortcut must not skip an excluded shadow.
        raw = b'def target():\n    pass\nclass Box:\n    alias = target\n    alias = absent\n    alias()\n'
        b, ex = run(raw, view(raw, [('alias = absent', 'STATEMENT')]))
        self.assertTrue(b['relations'][0]['unknown_remainder'])
        self.assertIn('CONTENT_BOUNDARY', b['relations'][0]['cause'])
        # Excluded writes through an admitted module alias affect its consumers;
        # excluded imports are never external catalog evidence or star answers.
        raw = b'import provider\nprovider.target = changed\nprovider.target()\n'
        b, ex = run(raw, view(raw, [('provider.target = changed', 'STATEMENT')]),
                    [('provider.py', 'APPLICATION', b'def target():\n    pass\n')])
        call = next(r for r in b['relations'] if r['question'] == 'CALLABLE_DECLARATION')
        self.assertTrue(call['unknown_remainder'])
        self.assertTrue(call['candidates'])
        c.read_neutral(c.canonical(b), ex)
        self.observations.append({'case': 'assignment_definition_delete_import_opaque_deferred_class', 'reader_status': 'PASS'})

    def test_selectors_fail_before_semantic_index(self):
        raw = 'def keep():\n    pass\n@decorator()\ndef gone():\n    return "café"\nkeep()\n'.encode()
        whole = '@decorator()\ndef gone():\n    return "café"'
        good = view(raw, [(whole, 'DEFINITION')])
        variants = []
        def variant(change):
            v = copy.deepcopy(good)
            change(v)
            variants.append(v)
        variant(lambda v: v['files'][0].update(sha256='0' * 64))
        variant(lambda v: v['files'][0].update(path='wrong.py'))
        variant(lambda v: v['files'][0]['exclusions'][0].update(span=[0, len(raw)+1]))
        variant(lambda v: v['files'][0]['exclusions'].append(copy.deepcopy(v['files'][0]['exclusions'][0])))
        variant(lambda v: v['files'][0]['exclusions'][0].update(span=[raw.index(b'gone'), raw.index(b'gone')+2]))
        variant(lambda v: v['files'][0]['exclusions'][0].update(span=[raw.index(b'def gone'), v['files'][0]['exclusions'][0]['span'][1]]))
        variant(lambda v: v['files'][0]['exclusions'][0].update(span=[raw.index(b'\xc3\xa9')+1, raw.index(b'\xc3\xa9')+2]))
        variant(lambda v: v['files'][0]['exclusions'][0].update(kind='STATEMENT'))
        variant(lambda v: v['files'][0]['exclusions'][0].update(span=[raw.index(b'decorator'), raw.index(b'decorator')+11]))
        variant(lambda v: v.update(authorities=[]))
        for ordinal, bad in enumerate(variants):
            with self.subTest(ordinal=ordinal), patch.object(native, 'NativeIndex', side_effect=AssertionError('semantic index reached')):
                with self.assertRaises(c.CoreError):
                    run(raw, bad)
        self.observations.append({'case': 'invalid_boundaries_fail_before_semantics', 'rows': len(variants)})

    def test_reader_view_joins_and_legacy_descriptors(self):
        raw = b'def keep():\n    pass\ndef gone():\n    pass\nkeep()\n'
        selection = view(raw, [('def gone():\n    pass', 'DEFINITION')])
        b, ex = run(raw, selection)
        _, r = c.read_neutral(c.canonical(b))
        self.assertEqual(r['independent_source_census'], 'NOT_SUPPLIED')
        stale = copy.deepcopy(b)
        stale['analysis']['interpretation']['source_view']['files'][0]['exclusions'][0]['reason'] = 'changed'
        with self.assertRaises(c.CoreError):
            c.read_neutral(c.canonical(stale))
        for implementation in (c.NAMESPACE_IMPLEMENTATION, c.EFFICIENCY_IMPLEMENTATION, c.LEGACY_IMPLEMENTATION):
            stale = copy.deepcopy(b)
            stale['analysis']['implementation'] = implementation
            with self.assertRaises(c.CoreError):
                c.read_neutral(c.canonical(stale))
        stale = copy.deepcopy(b)
        del stale['analysis']['interpretation']['source_view']
        with self.assertRaises(c.CoreError):
            c.read_neutral(c.canonical(stale))
        # Structural reader detects leaked facts even if an independent census
        # is absent. It does not pretend to recheck AST selector alignment.
        full, _ = run(raw)
        full['analysis']['interpretation']['source_view'] = selection
        a = full['analysis']
        a['context_id'] = c.aggregate_context(full['source_files'], a['provider_context'], a['interpretation'])
        for f in full['source_files']:
            f['membership_id'] = c.identity('membership', file_id=f['id'], context=a['context_id'], role=f['role'])
        with self.assertRaisesRegex(c.CoreError, 'excluded source subtree'):
            c.read_neutral(c.canonical(full))
        saved = json.loads((ROOT / 'tests/fixtures/wp049_048_package_sources.json').read_bytes())
        old, old_report = c.read_neutral_members({name: base64.b64decode(value) for name, value in saved['members'].items()})
        self.assertEqual(old['analysis']['implementation'], c.NAMESPACE_IMPLEMENTATION)
        self.assertEqual(old_report['status'], 'VALID')
        self.observations.append({'case': 'reader_structure_context_old_descriptor_guards', 'reader_status': 'PASS'})

    def test_cli_publication_receiving_and_fresh_witness(self):
        raw = b'from dependency import target\ndef ignored():\n    absent()\ntarget()\n'
        selection = view(raw, [('def ignored():\n    absent()', 'DEFINITION')])
        extra = b'def target():\n    pass\n'
        request = {'repository': 'generic-cli-view', 'source_view': selection,
            'files': [{'path': p, 'role': 'APPLICATION', 'bytes_base64': base64.b64encode(data).decode()}
                      for p, data in [('sample.py', raw), ('dependency.py', extra)]]}
        path = self.artifacts / 'request.json'
        path.write_bytes(c.canonical(request))
        command = [sys.executable, '-I', '-B', str(ROOT / 'wp1.py'), '--input', str(path)]
        def process(args, label):
            proc = subprocess.run(command + args, cwd=ROOT, capture_output=True, timeout=60)
            (self.artifacts / (label + '.stdout')).write_bytes(proc.stdout)
            (self.artifacts / (label + '.stderr')).write_bytes(proc.stderr)
            self.assertEqual(proc.returncode, 0, proc.stderr.decode())
            return json.loads(proc.stdout)
        package = self.artifacts / 'A'
        publication = process(['--output', str(package), '--allow-degraded'], 'A')
        self.packages.append(package)
        b, received = c.read_neutral_package(package)
        self.assertEqual(received['independent_source_census'], 'NOT_SUPPLIED')
        self.assertEqual(publication['publication']['report']['independent_source_census'], 'PASS')
        witness = process(['--output', str(self.artifacts / 'B.json'), '--semantic-witness'], 'B')
        self.assertEqual(evidence.compare_witness(publication, witness)['status'], 'PASS')
        corrupted = copy.deepcopy(witness)
        corrupted['binding']['interpretation']['source_view']['files'][0]['exclusions'][0]['reason'] = 'stale'
        with self.assertRaises(c.CoreError):
            evidence.compare_witness(publication, corrupted)
        with self.assertRaisesRegex(c.CoreError, 'include_view'):
            cli.load_capture(path)
        self.assertEqual(cli.load_capture(path, include_view=True)[-1], selection)
        self.observations.append({'case': 'public_cli_view_A_B_neutral_receiving', 'counts': received['counts'], 'reader_status': 'VALID'})
