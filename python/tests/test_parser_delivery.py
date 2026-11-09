"""Explicit Parser-only transport, neutral boundary and full-snapshot checks."""
import base64
import copy
import json
from pathlib import Path
import sys
import subprocess
import unittest
from check_support import artifact_directory
from unittest.mock import patch

from m2m_python_parser import common as c, cli, snapshot
from m2m_python_parser.native import analyze
from m2m_python_parser.capacity import Capacity, capacity
from parser_input_checks import assert_real_git
from real_input_support import ROOT, fixture_store, recorded


class Artifacts(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.artifacts = artifact_directory(cls.__name__)
        cls.packages,cls.observations=[],[]


class ParserGitChecks(Artifacts):
    fixture_request=None

    def test_real_git_parser_integrity(self):
        for label, stderr, hint in [('path-error', b"fatal: '$GIT_DIR' too big\n", True),
                                    ('other-error', b'fatal: object write failed\n', False)]:
            failed = subprocess.CompletedProcess(['git'], 128, b'', stderr)
            with patch('real_input_support.recorded', return_value=(failed, {})):
                with self.assertRaises(c.CoreError) as caught:
                    fixture_store(self.artifacts / label, [('a.py', 'APPLICATION', b'')])
            self.assertIn(stderr.decode().strip(), str(caught.exception))
            self.assertEqual('shorter module checkout and scratch path' in str(caught.exception), hint)
        request,package,bundle,report,graph,result,command=assert_real_git(self)
        self.assertEqual(report['independent_input_inventory'],'NOT_SUPPLIED')
        self.assertEqual(report['independent_source_census'],'NOT_SUPPLIED')
        self.observations.append({'case':'REAL_GIT_PARSER_ONLY','counts':report['counts'],'command':command,'costs':json.loads(result.stdout)})
        invalid = copy.deepcopy(request)
        invalid['git']['object_store'] = str(self.artifacts / 'absent-store')
        path = self.artifacts / 'failed-git-request.json'
        path.write_bytes(c.canonical(invalid))
        destination = self.artifacts / 'failed-git-package'
        args = [sys.executable, '-I', '-B', str(ROOT / 'wp1.py'), '--input', str(path), '--output', str(destination)]
        sidecar = destination.with_name(destination.name + '.git-failure.json')
        saved = None
        for attempt in range(2):
            failure = subprocess.run(args, capture_output=True, timeout=30)
            self.assertEqual(failure.returncode, 1)
            self.assertIn(b'FAILED: explicit local Git object-store directory unavailable', failure.stderr)
            self.assertNotIn(b'Traceback', failure.stderr)
            self.assertFalse(destination.exists())
            if attempt:
                self.assertIn(b'Git failure inventory could not be written', failure.stderr)
                self.assertEqual(sidecar.read_bytes(), saved)
            saved = sidecar.read_bytes()


class SnapshotChecks(Artifacts):
    def test_exact_tests_module_role_and_precedence(self):
        # Independently specified outcomes: no substring or inferred-role policy.
        roles = {
            'osler/dashboard/tests.py': 'TEST', 'osler/referral/tests.py': 'TEST',
            'tests.py': 'TEST', 'tests/ordinary.py': 'TEST', 'test/ordinary.py': 'TEST',
            'fixtures/ordinary.py': 'TEST', 'app/test_widget.py': 'TEST',
            'app/widget_test.py': 'TEST', 'app/conftest.py': 'TEST',
            'app/migrations/tests.py': 'MIGRATION', 'tests/migrations/step.py': 'MIGRATION',
            'tests/types.pyi': 'RESOLUTION_ONLY', 'migrations/tests.pyi': 'RESOLUTION_ONLY',
            'app/tests.pyi': 'RESOLUTION_ONLY', 'app/management/tests.py': 'TEST',
            'app/settings/tests.py': 'TEST', 'app/manage.py': 'MANAGEMENT',
            'app/settings.py': 'CONFIGURATION', 'app/contest.py': 'APPLICATION',
            'app/tests_helper.py': 'APPLICATION', 'app/mytests.py': 'APPLICATION',
            'testing/service.py': 'APPLICATION',
            'lms/lmstests/public/unittests/executers.py': 'APPLICATION',
        }
        for path, role in roles.items():
            with self.subTest(path=path):
                result = snapshot.disposition({'path': path, 'mode': '100644'}, ['.'], [])
                self.assertEqual((result['disposition'], result['role']), ('ADMITTED', role))
        for path, mode, excluded, expected in [
            ('vendor/tests.py', '100644', [], 'EXCLUDED_ENVIRONMENT_SECRET_VENDOR'),
            ('.env/tests.py', '100644', [], 'EXCLUDED_ENVIRONMENT_SECRET_VENDOR'),
            ('tests/secrets.py', '100644', [], 'EXCLUDED_ENVIRONMENT_SECRET_VENDOR'),
            ('student/tests.py', '100644', ['student'], 'EXCLUDED_PAYLOAD_POLICY'),
            ('tests/readme.txt', '100644', [], 'NON_PYTHON'),
            ('tests.py', '120000', [], 'SYMLINK'), ('tests.py', '160000', [], 'GITLINK')]:
            result = snapshot.disposition({'path': path, 'mode': mode}, ['.'], excluded)
            self.assertEqual(result, {'disposition': expected})

    def test_optional_type_comments_do_not_gate_core_syntax(self):
        from m2m_python_parser import __version__
        self.assertEqual(c.IMPLEMENTATION, 'm2m-python-parser-' + __version__)
        raw = b'''from typing import TYPE_CHECKING as TC
def marker(): pass
value = {  # type: dict[str, Ghost]
    "value": marker(),
}
result = marker(  # type: Ghost
)
def f(arg: marker()) -> marker():
    if TC:
        marker()
'''
        entries = [('app.py', 'APPLICATION', raw),
                   ('broken.py', 'TEST', b'def broken(:\n')]
        bundle, expected = analyze('core-syntax', entries)
        _, report = c.read_neutral(c.canonical(bundle), expected)
        files = {f['path']: f for f in bundle['source_files']}
        self.assertEqual(files['app.py']['parse_status'], 'PARSED')
        self.assertEqual(base64.b64decode(files['app.py']['bytes_base64']), raw)
        self.assertEqual(files['app.py']['id'], c.file_identity('core-syntax', 'app.py', c.digest(raw)))
        self.assertEqual((files['broken.py']['parse_status'], files['broken.py']['cause']), ('FAILED', 'SyntaxError'))
        self.assertEqual(report['independent_input_inventory'], 'PASS')
        self.assertEqual(report['independent_source_census'], 'PASS')
        calls = [r for r in bundle['relations'] if r['question'] == 'CALLABLE_DECLARATION']
        self.assertEqual(len(calls), 5)
        self.assertEqual(sum(r['type_purpose'] == 'TYPE_ONLY' for r in calls), 1)
        annotations = [r for r in calls if r['site']['evaluation_role'] == 'DEFERRED_ANNOTATION']
        self.assertEqual(len(annotations), 2)
        self.assertTrue(all(r['unknown_remainder'] and 'ANNOTATION_INTERPRETATION' in r['cause'] for r in annotations))
        self.assertEqual(bundle['analysis']['interpretation']['frontend_policy'], c.FRONTEND_POLICY)
        self.assertTrue(all(value == 'NOT_SELECTED' for value in bundle['analysis']['optional_capabilities'].values()))
        for field, value in [('implementation', 'm2m-python-parser-0.4.1-core-syntax'),
                             ('interpretation', {k: v for k, v in bundle['analysis']['interpretation'].items() if k != 'frontend_policy'})]:
            changed = copy.deepcopy(bundle)
            changed['analysis'][field] = value
            with self.assertRaises(c.CoreError):
                c.read_neutral(c.canonical(changed))

    def test_aggregate_catalog_effects_remain_conservative(self):
        model = ('app/models.py', 'APPLICATION', b'from django.db import models\nclass Item(models.Model):\n    parent = models.ForeignKey("self")\n    active = models.BooleanField()\n')
        framework = {'catalog': 'django-3.2-static-v1', 'apps': [{'name': 'app', 'label': 'app'}]}
        # Expected effects are specified from the source witness, not generated
        # by the mapper. Disjoint explicit module branches now remain exact.
        scenarios = [
            (b'', ''),
            (b'import django.conf.locale\nif flag:\n    django.conf.locale.LANG_INFO = value\n', ''),
            (b'import django.conf.locale as locale\nAlias = locale\nAlias.OTHER_MEMBER = value\n', ''),
            (b'from django.db import models\ndef inspect_value(obj):\n    return isinstance(obj, models.Model)\n', 'django.db.models.Model'),
            (b'from django.db import models\ndef inspect_value(obj):\n    return isinstance(obj, models.ForeignKey)\n', 'django.db.models.ForeignKey'),
            (b'from django.db import models\ndef isinstance(*args): pass\nisinstance(obj, models.ForeignKey)\n', 'django.db.models.ForeignKey'),
            (b'from django.db.models import ForeignKey as FK\nAlias = FK\nAlias.attribute = value\n', 'django.db.models.ForeignKey'),
            (b'from django.db import models as dm\nAlias = dm\nAlias.ForeignKey = custom\n', 'django.db.models.ForeignKey'),
            (b'import django.db.models\ndjango.db = custom\n', 'django.db'),
            (b'import django.conf.locale as locale\nfrom django.db import models\nreceiver = locale if flag else models\nreceiver.member = value\n', 'django.db.models'),
            (b'import django.conf.locale\ndjango.unproved.member = value\n', 'django'),
            (b'from django.conf import unproved as alias\nalias.member = value\n', 'django'),
            (b'from django.conf import unproved as alias\nopaque(alias)\n', 'django'),
            (b'from django.db import models\nmodels[key] = value\n', 'django.db.models'),
            (b'from django.db import models\nsetattr(models, name, value)\n', 'django.db.models'),
            (b'from django.db import models\ngetattr(models, name).member = value\n', 'django.db.models'),
            (b'from django.db import models\nAlias = models\nopaque(Alias)\n', 'django.db.models'),
            (b'from django.db import models\nbag = [models.ForeignKey]\nopaque(bag)\n', 'django.db.models.ForeignKey'),
            (b'import django.conf.locale\nfrom django.db import models\ndjango.conf.locale.alias = models\n', 'django.db.models'),
            (b'from django.db import models\nmodels.CharField(models.Model)\nopaque(models.CharField)\n', 'django.db.models.Model'),
            (b'from django.db import models\nopaque(models.CharField)\nmodels.CharField(models.Model)\n', 'django.db.models.Model'),
        ]
        mutation_shapes = set()
        for effect, blocked in scenarios:
            with self.subTest(effect=effect):
                bundle, expected = analyze('aggregate-limits', [model, ('effects.py', 'APPLICATION', effect)], framework_context=framework)
                c.read_neutral(c.canonical(bundle), expected)
                relation = next(r for r in bundle['relations'] if r['question'] == 'MODEL_RELATION_TARGET' and 'ForeignKey(' in r['site']['text'])
                self.assertEqual(relation['status'], 'RECOVERED_PARTIAL' if blocked else 'RESOLVED_LOCAL')
                self.assertEqual(relation['framework']['recognition'], 'PARTIAL_RELATIONSHIP' if blocked else 'RELATIONSHIP')
                self.assertEqual(relation['unknown_remainder'], bool(blocked))
                if blocked:
                    self.assertIn('CATALOG_EFFECT:' + blocked, relation['cause'].split(';'))
                    self.assertNotIn('target', relation)
                    ref = relation['candidates'][0]
                else:
                    self.assertEqual(relation['cause'], '')
                    ref = relation['target']
                self.assertEqual(ref['id'], relation['site']['owner_id'])
                self.assertEqual(relation['framework']['raw_target'], '"self"')
                entity = next(e for e in bundle['entities'] if e['id'] == ref['id'])
                self.assertEqual((entity['kind'], entity['name']), ('TYPE', 'Item'))
                self.assertEqual(entity['file_id'], relation['site']['file_id'])
                shape = next(f for f in bundle['framework_candidates'] if f['site_id'] == relation['site']['id'])['provenance']['owner_status']
                if blocked and shape not in mutation_shapes:
                    mutation_shapes.add(shape)
                    for mutation in (['unprove_owner'] if shape == 'SOURCE_BACKED' else ['promote', 'erase_constructor', 'unprove_owner']):
                        bad = copy.deepcopy(bundle)
                        r = next(r for r in bad['relations'] if r['id'] == relation['id'])
                        candidate = next(f for f in bad['framework_candidates'] if f['site_id'] == r['site']['id'])
                        if mutation == 'promote':
                            r.update(status='RESOLVED_LOCAL', target=r['candidates'][0], candidates=[], unknown_remainder=False, completeness='COMPLETE_WITHIN_CONTEXT', cause='')
                        elif mutation == 'erase_constructor':
                            candidate['provenance']['constructor_candidates'] = []
                        else:
                            candidate['provenance']['owner_status'] = 'UNPROVEN'
                        guard = {'promote': 'partial provenance promoted to exact target',
                                 'erase_constructor': 'catalog candidate/symbol join',
                                 'unprove_owner': 'model owner provenance causes' if shape == 'SOURCE_BACKED'
                                 else 'partial relationship provenance'}[mutation]
                        with self.assertRaisesRegex(c.CoreError, guard): c.read_neutral(c.canonical(bad), expected)
        self.assertEqual(mutation_shapes, {'SOURCE_BACKED', 'PARTIAL'})
        # Unavailable/local framework providers cannot become external catalog
        # candidates. A plain nonmodel class cannot acquire a guessed self target.
        unavailable = {'roots': ['.'], 'precedence': 'ORDERED', 'unavailable': [
            {'root': '.', 'module': 'django.db.models', 'cause': 'UNREADABLE_CAPTURE'}]}
        for extra, context in [([], unavailable), ([('django.py', 'RESOLUTION_ONLY', b'object = 1\n')], None)]:
            bundle, expected = analyze('blocked-provider', [model, *extra], context, framework_context=framework)
            c.read_neutral(c.canonical(bundle), expected)
            self.assertTrue(all(f['classification'] == 'UNKNOWN' and not f['provenance']['constructor_candidates'] for f in bundle['framework_candidates']))
        for text in [b'from django.db import models\nclass Plain:\n    field = models.ForeignKey("self")\n',
                     b'from django.db import models\nCtor = models.ForeignKey if flag else models.ManyToManyField\nclass Item(models.Model):\n    field = Ctor("self")\n']:
            bundle, expected = analyze('no-complete-chain', [('app/models.py','APPLICATION',text)], framework_context=framework)
            c.read_neutral(c.canonical(bundle), expected)
            r = next(r for r in bundle['relations'] if r['question'] == 'MODEL_RELATION_TARGET')
            self.assertEqual(r['status'], 'UNRESOLVED')
            self.assertEqual(r['framework']['raw_target'], '"self"')
            self.assertFalse(r['candidates'])
        dynamic = model[2].replace(b'"self"', b'settings.AUTH_USER_MODEL')
        bundle, expected = analyze('dynamic-model-target', [('app/models.py','APPLICATION',dynamic),
            ('effects.py','APPLICATION',b'from django.db import models\nopaque(models.ForeignKey)\n')], framework_context=framework)
        c.read_neutral(c.canonical(bundle), expected)
        r = next(r for r in bundle['relations'] if r['question'] == 'MODEL_RELATION_TARGET' and 'ForeignKey(' in r['site']['text'])
        self.assertEqual((r['status'], r['framework']['recognition']), ('UNRESOLVED', 'PARTIAL_RELATIONSHIP'))
        self.assertIn('DIRECT_MODEL_TARGET_UNPROVEN', r['cause'])
        self.assertEqual(r['framework']['raw_target'], 'settings.AUTH_USER_MODEL')

    def test_parameter_alias_is_not_direct_parameter_binding(self):
        b,e=analyze('parameter-alias',[('app.py','APPLICATION',
            b'def run(callback):\n    alias = callback\n    alias()\n    callback()\n')])
        _,report=c.read_neutral(c.canonical(b),e)
        calls={r['site']['text']:r for r in b['relations'] if r['question']=='CALLABLE_DECLARATION'}
        self.assertNotIn('binding',calls['alias()'])
        self.assertIn('binding',calls['callback()'])
        self.assertTrue(calls['alias()']['unknown_remainder'])
        self.assertIn('PARAMETER',calls['alias()']['cause'])
        self.assertEqual(report['counts']['calls'],2)
        nested,expected=analyze('parameter-shadow-alias',[('app.py','APPLICATION',
            b'def outer(p):\n    q = p\n    def inner():\n        p = q\n        p()\n')])
        c.read_neutral(c.canonical(nested),expected)
        self.assertNotIn('binding',next(r for r in nested['relations'] if r['question']=='CALLABLE_DECLARATION'))

    def test_neutral_capacity_and_stubs(self):
        entries=[('pkg/__init__.py','APPLICATION',b''),('pkg/types.pyi','RESOLUTION_ONLY',b'class Item: ...\n'),
                 ('tests/test_item.py','TEST',b'from pkg.types import Item\nItem()\n')]
        b,e=analyze('neutral',entries)
        with patch.object(c,'project_validated',side_effect=AssertionError('preview invoked')):
            raw=c.canonical(b); _,report=c.read_neutral(raw,e)
            package=cli.publish(b,self.artifacts/'neutral',e,allow_degraded=True)
            fresh,fresh_report=c.read_neutral_package(package)
        self.assertEqual(len(fresh['source_files']),3)
        self.assertEqual(fresh_report['independent_input_inventory'],'NOT_SUPPLIED')
        self.assertTrue(any(e['name']=='pkg.types' for e in b['entities']))
        call = next(r for r in fresh['relations'] if r['question'] == 'CALLABLE_DECLARATION')
        self.assertEqual(call['status'], 'RESOLVED_LOCAL')
        target = next(e for e in fresh['entities'] if e['id'] == call['target']['id'])
        provider = next(f for f in fresh['source_files'] if f['id'] == target['file_id'])
        self.assertEqual((provider['path'], provider['role'], target['name'], target['span']),
                         ('pkg/types.pyi', 'RESOLUTION_ONLY', 'Item', [0, 15]))
        small=capacity(Capacity().record()|{'files':2})
        with self.assertRaises(c.CoreError): analyze('neutral',entries,capacity=small)
        with self.assertRaises(c.CoreError): c.read_neutral(raw,capacity=small)
        with self.assertRaises(c.CoreError): capacity(Capacity().record()|{'files':10001})
        with self.assertRaises(c.CoreError): c.read_neutral(raw,capacity=capacity(Capacity().record()|{'package_bytes':32}))
        self.packages.append(package)

    def test_snapshot_excluded_namespace_initializer(self):
        inputs=[('ns/__init__.py','APPLICATION',b'raise RuntimeError("never execute")\n'),
                ('ns/mod.py','APPLICATION',b'def f(): pass\n'),
                ('app.py','APPLICATION',b'from ns import mod\nmod.f()\n')]
        git=fixture_store(self.artifacts/'excluded-init-fixture',inputs)
        descriptor={'repository':'excluded-init','capacity':Capacity().record(),'snapshot':{
            'object_store':git['object_store'],'commit':git['commit'],'tree':git['tree'],
            'roots':['.'],'exclude_prefixes':['ns/__init__.py'],'policy':snapshot.POLICY}}
        prepared=snapshot.prepare(descriptor,self.artifacts/'excluded-init-prepared',Capacity())
        entries,custody,context,framework,_=snapshot.load_prepared(prepared,Capacity())
        self.assertEqual({p for p,_,_ in entries},{'ns/mod.py','app.py'})
        self.assertEqual(context['unavailable'],[{'root':'.','module':'ns','cause':'EXCLUDED_CAPTURE'}])
        b,e=analyze('excluded-init',entries,context,git_provenance=custody,framework_context=framework)
        c.read_neutral(c.canonical(b),e)
        self.assertFalse(any(p['kind']=='NAMESPACE' for p in b['build_units'][0]['provider_symbols']))
        self.assertTrue(all(r['unknown_remainder'] and 'EXCLUDED_CAPTURE' in r['cause'] for r in b['relations']))
        # An excluded initializer outside every import root is not a blocker.
        outside=[('src/'+p,role,raw) for p,role,raw in inputs]+[('vendor/__init__.py','APPLICATION',b'')]
        git2=fixture_store(self.artifacts/'excluded-outside-root-fixture',outside)
        spec2={'repository':'excluded-outside-root','capacity':Capacity().record(),'snapshot':{
            'object_store':git2['object_store'],'commit':git2['commit'],'tree':git2['tree'],
            'roots':['src'],'exclude_prefixes':['src/ns/__init__.py'],'policy':snapshot.POLICY}}
        prepared2=snapshot.prepare(spec2,self.artifacts/'excluded-outside-root-prepared',Capacity())
        _,_,context2,_,_=snapshot.load_prepared(prepared2,Capacity())
        self.assertEqual(context2['roots'],['src'])
        self.assertEqual(context2['unavailable'],[{'root':'src','module':'ns','cause':'EXCLUDED_CAPTURE'}])
        self.observations.append({'case':'KNOWN_EXCLUDED_INITIALIZER_BLOCKS_NAMESPACE','reader_status':'PASS'})

    def test_snapshot_tree_proof_roles_context_and_rejection(self):
        entries=[('app/__init__.py','APPLICATION',b''),
            ('app/apps.py','APPLICATION',b'from django.apps import AppConfig\nclass Config(AppConfig):\n    name="app"\n    label="actual"\n'),
            ('app/models.py','APPLICATION',b'from django.db import models\nclass Item(models.Model):\n    parent=models.ForeignKey("self",on_delete=models.CASCADE)\n'),
            ('config/settings.py','CONFIGURATION',b'INSTALLED_APPS=["app"]\n'),
            ('app/migrations/a.py','MIGRATION',b'# Generated by Django\n'),
            ('tests/test_x.py','TEST',b'def test_x(): pass\n'),
            ('osler/dashboard/tests.py','TEST',b'class TestDashboard:\n    def test_page(self): return 1\n'),
            ('osler/referral/tests.py','TEST',b'from osler.dashboard.tests import TestDashboard\nTestDashboard()\n'),
            ('app/uses_test_provider.py','APPLICATION',b'from osler.dashboard.tests import TestDashboard\nTestDashboard()\n'),
            ('lms/lmstests/public/unittests/executers.py','APPLICATION',b'class Executor: pass\nExecutor()\n'),
            ('tools/generated.py','GENERATED',b'# Generated by fixture\ndef generated(): pass\n'),
            ('student/answer.py','APPLICATION',b'raise RuntimeError("MUST NEVER RUN")\n'),
            ('.envs/private.py','APPLICATION',b'not source; MUST NOT PARSE'),
            ('app/types.pyi','RESOLUTION_ONLY',b'class Stub: ...\n'),
            ('tools/broken.py','APPLICATION',b'def broken(:\n')]
        independently_expected = {p: (role, raw) for p, role, raw in entries
                                  if p not in {'student/answer.py', '.envs/private.py'}}
        git=fixture_store(self.artifacts/'snapshot-fixture',entries)
        descriptor={'repository':'snapshot-fixture','capacity':Capacity().record(),'snapshot':{
            'object_store':git['object_store'],'commit':git['commit'],'tree':git['tree'],
            'roots':['src'],'exclude_prefixes':['student'],'policy':snapshot.POLICY}}
        request_path = self.artifacts / 'snapshot-request.json'
        request_path.write_bytes(c.canonical(descriptor))
        command = [sys.executable, '-I', '-B', str(ROOT / 'wp1.py'), '--input', str(request_path)]
        result, _ = recorded(command + ['--output', str(self.artifacts / 'inventory'), '--inventory-snapshot'],
                             self.artifacts, 'inventory-cli')
        self.assertEqual(result.returncode, 0, result.stderr)
        # Inventory also supports a minimal pin-only descriptor, unlike preparation.
        minimal = {k: git[k] for k in ('object_store', 'commit', 'tree')}
        proof = snapshot.inventory_tree(minimal, self.artifacts / 'minimal-inventory', Capacity())
        self.assertEqual(proof, c.strict_json((self.artifacts / 'inventory/tree-proof.json').read_bytes()))
        descriptor['snapshot']['tree_proof'] = str(self.artifacts / 'inventory/tree-proof.json')
        request_path.write_bytes(c.canonical(descriptor))
        result, _ = recorded(command + ['--output', str(self.artifacts / 'prepared'), '--prepare-snapshot'],
                             self.artifacts, 'prepare-cli')
        self.assertEqual(result.returncode, 0, result.stderr)
        prepared=c.strict_json((self.artifacts / 'prepared/request.json').read_bytes())
        entries,custody,context,framework,costs=snapshot.load_prepared(prepared,Capacity())
        self.assertEqual({p: (role, raw) for p, role, raw in entries}, independently_expected)
        self.assertEqual(len(entries),13)
        self.assertEqual(framework['apps'], [])
        self.assertEqual(context['roots'],['src','.'])
        b,e=analyze('snapshot-fixture',entries,context,framework_context=framework,git_provenance=custody)
        _,report=c.read_neutral(c.canonical(b),e)
        self.assertEqual(report['counts']['parsed_files'],12)
        self.assertEqual(report['independent_source_census'],'PASS')
        target = next(r for r in b['relations'] if r['question'] == 'MODEL_RELATION_TARGET')
        self.assertEqual(target['status'], 'RESOLVED_LOCAL')
        # Use the same prepared request/fixture through the subject CLI route.
        output = self.artifacts / 'prepared-cli'
        command = [sys.executable, '-I', '-B', str(ROOT/'wp1.py'), '--input',
                   str(self.artifacts/'prepared/request.json'), '--output', str(output), '--allow-degraded']
        result, command_record = recorded(command, self.artifacts, 'prepared-cli-run')
        self.assertEqual(result.returncode, 0, result.stderr)
        fresh, fresh_report = c.read_neutral_package(output)
        self.assertEqual(fresh, b)
        self.assertEqual(fresh_report['independent_source_census'], 'NOT_SUPPLIED')
        self.packages.append(output)
        files = {f['path']: f for f in b['source_files']}
        self.assertEqual({p: f['role'] for p, f in files.items()},
                         {p: role for p, (role, _) in independently_expected.items()})
        for path in ['osler/referral/tests.py', 'app/uses_test_provider.py']:
            call = next(r for r in b['relations'] if r['site']['file_id'] == files[path]['id']
                        and r['question'] == 'CALLABLE_DECLARATION')
            self.assertEqual(call['status'], 'RESOLVED_LOCAL')
            self.assertEqual(call['target']['locality'], 'LOCAL')
            target = next(e for e in b['entities'] if e['id'] == call['target']['id'])
            self.assertEqual(target['file_id'], files['osler/dashboard/tests.py']['id'])
        # Role changes affect membership/context, never physical facts or requests.
        legacy_entries = [(p, 'APPLICATION' if p in {'osler/dashboard/tests.py', 'osler/referral/tests.py'} else role, raw)
                          for p, role, raw in entries]
        legacy, _ = analyze('snapshot-fixture', legacy_entries, context, framework_context=framework)
        self.assertEqual(b['entities'], legacy['entities'])
        self.assertEqual({f['id'] for f in b['source_files']}, {f['id'] for f in legacy['source_files']})
        semantic = lambda bundle: sorted(c.canonical({k: v for k, v in r.items() if k not in {'id', 'context_id'}})
                                         for r in bundle['relations'])
        self.assertEqual(semantic(b), semantic(legacy))
        inv=c.strict_json(Path(prepared['prepared_snapshot']['inventory']).read_bytes())
        dispositions={r['path']:r['disposition'] for r in inv['entries']}
        self.assertEqual(dispositions['student/answer.py'],'EXCLUDED_PAYLOAD_POLICY')
        self.assertEqual(dispositions['.envs/private.py'],'EXCLUDED_ENVIRONMENT_SECRET_VENDOR')
        # Fresh files with valid digests must still fail a wrong policy or role.
        for label, mutate, message in [
            ('old-policy', lambda value: value.update(policy='authored-python-full-snapshot-v1'), 'prepared repository/policy'),
            ('missing-entries', lambda value: value.pop('entries'), 'prepared inventory fields'),
            ('bad-context', lambda value: value.update(context_evidence=[]), 'prepared context_evidence'),
            ('bad-entry', lambda value: value.update(entries=[[]]), 'prepared entry fields'),
            ('bad-proof', lambda value: value.update(commit_bytes_base64='!'), 'snapshot proof commit_bytes_base64'),
            ('wrong-role', lambda value: next(r for r in value['entries'] if r['path']=='osler/dashboard/tests.py').update(role='APPLICATION'), 'prepared source role')]:
            altered = copy.deepcopy(inv); mutate(altered)
            altered_raw = c.canonical(altered)
            altered_path = self.artifacts / (label + '.json'); altered_path.write_bytes(altered_raw)
            wrong = copy.deepcopy(prepared)
            wrong['prepared_snapshot'].update(inventory=str(altered_path), inventory_sha256=c.digest(altered_raw))
            with self.assertRaisesRegex(c.CoreError, message): snapshot.load_prepared(wrong, Capacity())
        wrong=copy.deepcopy(prepared); wrong['prepared_snapshot']['inventory_sha256']='0'*64
        with self.assertRaises(c.CoreError): snapshot.load_prepared(wrong,Capacity())
        trees=dict(inv['tree_objects']); oid=next(iter(trees)); trees[oid]=base64.b64encode(b'wrong').decode()
        with self.assertRaises(c.CoreError): snapshot.proven_entries(inv['tree'],trees,Capacity())
        self.assertEqual(snapshot.disposition({'path':'x\n.py','mode':'100644'},['.'],[])['disposition'],'UNSAFE_PATH')
        self.observations.append({'case':'FULL_SNAPSHOT_SYNTHETIC_RAW_TREE_PROOF','counts':report['counts']})
