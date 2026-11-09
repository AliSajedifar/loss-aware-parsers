"""Handwritten 0.4.4 failure witnesses; source snippets are never executed."""
import base64
import copy
import io
import subprocess
import sys
import time
import unittest
from check_support import ROOT, artifact_directory
from contextlib import redirect_stderr
from unittest.mock import patch

from m2m_python_parser import common as c, cli, snapshot
from m2m_python_parser.intake import capture
from m2m_python_parser.native import analyze, NativeIndex


class ReviewFixChecks(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.artifacts = artifact_directory(cls.__name__)
        cls.packages = []
        cls.observations = []

    def read(self, files, context=None, framework=None):
        entries = [(p, 'APPLICATION', s.encode()) for p, s in files.items()]
        b, e = analyze('review-witness', entries, context, framework_context=framework)
        _, report = c.read_neutral(c.canonical(b), e)
        self.assertEqual(report['status'], 'VALID')
        self.observations.append({'case':'repair_fixture','sources':files,'reader_status':report['status'],
            'assessments':[{'question':r['question'],'text':r['site']['text'],'span':r['site']['span'],
                'status':r['status'],'unknown_remainder':r['unknown_remainder'],'cause':r['cause'],
                'addresses':[list(self.address(b,ref)) for ref in ([r['target']] if 'target' in r else r['candidates'])]}
                for r in b['relations'] if r['question'] in {'CALLABLE_DECLARATION','BASE_DECLARATION'}],
            'stars':[{'provider':r['provider_name'],'names':r['export_names'],'complete':r['export_complete']}
                     for r in b['relations'] if 'export_names' in r]})
        return b, e

    def calls(self, b, text):
        return sorted((r for r in b['relations'] if r['question'] == 'CALLABLE_DECLARATION'
                       and r['site']['text'] == text), key=lambda r: r['site']['span'])

    def address(self, b, ref):
        entity = next(e for e in b['entities'] if e['id'] == ref['id'])
        path = next(f['path'] for f in b['source_files'] if f['id'] == entity['file_id'])
        return path, entity['span'], entity['name']

    def test_class_use_site_and_scope_controls(self):
        b, _ = self.read({'app.py': 'def f(): pass\nclass C:\n    f()\n    f = f\n    f()\n    def f(): pass\n    f()\n    def method(self): f()\n    items = [f() for x in xs]\n'})
        calls = self.calls(b, 'f()')
        for call in calls[:2] + calls[3:]:
            self.assertEqual(self.address(b, call['target']), ('app.py', [0, 13], 'f'))
        # Existing whole-block ambiguity is retained between preceding stores.
        self.assertEqual(len(calls[2]['candidates']), 2)
        for directive in ['global f', 'nonlocal f']:
            text = 'def f(): pass\ndef outer():\n    def f(): pass\n    class C:\n        ' + directive + '\n        f()\n'
            b, _ = self.read({'app.py': text})
            call, = self.calls(b, 'f()')
            self.assertEqual(call['status'], 'RESOLVED_LOCAL')
            self.assertEqual(self.address(b, call['target'])[1][0], 0 if directive == 'global f' else 31)
        b, _ = self.read({'app.py': 'def outer():\n    def f(): pass\n    class C:\n        f()\n'})
        self.assertEqual(self.calls(b, 'f()')[0]['status'], 'RESOLVED_LOCAL')
        b, _ = self.read({'app.py': 'class C:\n    def f(): pass\n    f()\n'})
        self.assertEqual(self.address(b, self.calls(b, 'f()')[0]['target'])[1], [13, 26])
        # One authored call; loop iterations do not create additional sites.
        # Handwritten byte addresses distinguish module and class declarations.
        loop_cases = [
            ('for_back_edge', 'def f(): pass\nclass C:\n    for _ in (0, 1):\n        f()\n        def f(): pass\n',
             52, [0, 64], [0, 64], True),
            ('while_body', 'def f(): pass\nclass C:\n    while flag:\n        f()\n        def f(): pass\n',
             47, [0, 59], [0, 59], True),
            ('while_test', 'def f(): pass\nclass C:\n    while f():\n        def f(): pass\n',
             33, [0, 46], [0, 46], True),
            ('nested_loop', 'def f(): pass\nclass C:\n    for _ in (0, 1):\n        for x in xs:\n            f()\n        def f(): pass\n',
             77, [0, 89], [0, 89], True),
            ('no_write', 'def f(): pass\nclass C:\n    for _ in (0, 1):\n        f()\n',
             52, [0], [0], False),
            ('outside_loop', 'def f(): pass\nclass C:\n    for _ in (0, 1):\n        f()\n    def f(): pass\n',
             52, [0, 60], [0], False),
            ('loop_else', 'def f(): pass\nclass C:\n    for _ in (0, 1):\n        f()\n    else:\n        def f(): pass\n',
             52, [0, 74], [0], False),
            ('while_else', 'def f(): pass\nclass C:\n    while flag:\n        f()\n    else:\n        def f(): pass\n',
             47, [0, 69], [0], False),
            ('for_iterable', 'def f(): pass\nclass C:\n    for _ in f():\n        def f(): pass\n',
             36, [0, 49], [0], False),
            ('preceding_local', 'def f(): pass\nclass C:\n    def f(): pass\n    for _ in (0, 1):\n        f()\n        def f(): pass\n',
             70, [0, 27, 82], [27, 82], True),
            ('alias', 'def f(): pass\ndef g(): pass\nclass C:\n    for _ in (0, 1):\n        f()\n        f = g\n',
             66, [0, 14], [0, 14], True),
            ('self_alias', 'def f(): pass\nclass C:\n    for _ in (0, 1):\n        f()\n        f = f\n',
             52, [0], [0], True)]
        for label, text, call_start, declarations, selected, partial in loop_cases:
            with self.subTest(class_loop=label):
                b, _ = self.read({'app.py': text})
                call, = self.calls(b, 'f()')
                fid = b['source_files'][0]['id']
                functions = [e for e in b['entities'] if e['native_kind'] == 'FUNCTION']
                expected_ids = {c.entity_identity(fid, 'EXECUTABLE', [start, start + 13])
                                for start in selected}
                self.assertEqual({tuple(e['span']) for e in functions},
                                 {(start, start + 13) for start in declarations})
                owner = next(e['id'] for e in b['entities'] if e['name'] == 'C')
                module = next(e['id'] for e in b['entities'] if e['kind'] == 'MODULE')
                for entity in functions:
                    self.assertEqual(entity['owner_id'], module if entity['span'][0] in
                                     ([0, 14] if label == 'alias' else [0]) else owner)
                self.assertEqual((len(b['invocation_sites']), call['site']['span'],
                                  call['site']['owner_id'], call['site']['evaluation_owner_id']),
                                 (1, [call_start, call_start + 3], owner, owner))
                self.assertEqual(call['unknown_remainder'], partial)
                self.assertEqual(call['completeness'], 'PARTIAL' if partial else 'COMPLETE_WITHIN_CONTEXT')
                if partial:
                    self.assertNotIn('target', call)
                    self.assertEqual({ref['id'] for ref in call['candidates']}, expected_ids)
                    self.assertEqual(call['status'], 'AMBIGUOUS' if len(selected) > 1 else 'RECOVERED_PARTIAL')
                    self.assertIn('CLASS_LOOP_CARRIED_BINDING', call['cause'])
                    self.assertNotIn('CLASS_BINDING_WORK_BOUND', call['cause'])
                else:
                    self.assertEqual((call['status'], call['candidates']), ('RESOLVED_LOCAL', []))
                    self.assertEqual({call['target']['id']}, expected_ids)

        for text in ['def f(): pass\nclass C:\n    def f(): pass\n    del f\n    f()\n',
                     'def f(): pass\nclass C:\n    def f(): pass\n    for _ in (0, 1):\n        del f\n        f()\n']:
            b, _ = self.read({'app.py': text})
            call, = self.calls(b, 'f()')
            self.assertTrue(call['unknown_remainder'])
            self.assertIn(('app.py', [0, 13], 'f'), [self.address(b, r) for r in call['candidates']])

        # Only eager evaluation lacks an available prior module declaration.
        # A deferred body's answer is provenance, not an invocation schedule.
        for prefix, eager in [("x=open('p')\n", True),
                ("class C:\n    x=open('p')\n", True),
                ("class C(open('p')): pass\n", True),
                ("def g(x=open('p')): pass\n", True),
                ("xs=[open('p') for x in (1,)]\n", True),
                ("xs=(open('p') for x in (1,))\n", False),
                ("def g():\n    return open('p')\n", False),
                ("def g():\n    class C:\n        x=open('p')\n", False)]:
            with self.subTest(eager_prefix=prefix):
                b, _ = self.read({'app.py': prefix + 'def open(p): pass\n'})
                call, = self.calls(b, "open('p')")
                self.assertEqual(call['unknown_remainder'], eager)
                refs = call['candidates'] if eager else [call['target']]
                self.assertEqual([self.address(b, r) for r in refs],
                                 [('app.py', [len(prefix), len(prefix)+17], 'open')])

    def test_private_effective_names_and_boundaries(self):
        for cls, expected in [('C', '_C__f'), ('__C', '_C__f'), ('___', '__f')]:
            text = 'def __f(): pass\ndef _C__f(): pass\nclass '+cls+':\n    def method(self):\n        __f()\n        _C__f()\n'
            b, _ = self.read({'app.py': text})
            call, = self.calls(b, '__f()')
            self.assertEqual(self.address(b, call['target']),
                             ('app.py', [16, 33] if expected == '_C__f' else [0, 15], expected))
            self.assertEqual(self.address(b, self.calls(b, '_C__f()')[0]['target']), ('app.py', [16, 33], '_C__f'))
        dep = 'def __f(): pass\ndef _C__f(): pass\ndef normal(): pass\ndef __dunder__(): pass\n'
        text = ('class C:\n    from dep import __f as __alias\n    __alias()\n'
                '    import dep as __dep\n    __dep.__f()\n'
                '    from dep import normal, __dunder__\n    normal()\n    __dunder__()\n'
                '    def method(self, __p):\n        __p()\n'
                '        def inner():\n            __p()\n')
        b, _ = self.read({'dep.py': dep, 'app.py': text})
        for spelling, span, name in [('__alias()', [16,33], '_C__f'), ('__dep.__f()', [16,33], '_C__f'),
                                     ('normal()', [34,52], 'normal'), ('__dunder__()', [53,75], '__dunder__')]:
            self.assertEqual(self.address(b, self.calls(b, spelling)[0]['target']), ('dep.py', span, name))
        for call in self.calls(b, '__p()'):
            self.assertEqual(self.address(b, call['binding']), ('app.py', [text.index('__p):'),text.index('__p):')+3], '__p'))
            self.assertEqual(call['status'], 'UNRESOLVED')
        # A nested class resets its body context; its base uses the outer one.
        text = ('class _C__B: pass\nclass _D__B: pass\nclass C:\n'
                '    class D(__B):\n        def method(self):\n            __B()\n')
        b, _ = self.read({'app.py': text})
        base, = [r for r in b['relations'] if r['question']=='BASE_DECLARATION']
        self.assertEqual(self.address(b, base['target']), ('app.py', [0,17], '_C__B'))
        self.assertEqual(self.address(b, self.calls(b, '__B()')[0]['target']), ('app.py', [18,35], '_D__B'))
        # Private declarations, nonlocal/global routing and nested functions.
        text = ('def _C__f(): pass\nclass C:\n    def method(self):\n'
                '        global __f\n        __f()\n'
                '        def __local(): pass\n'
                '        def inner():\n            nonlocal __local\n            __local()\n'
                '        __alias=__local\n        __alias()\n')
        b, _ = self.read({'app.py': text})
        self.assertEqual(self.address(b,self.calls(b,'__f()')[0]['target']),('app.py',[0,17],'_C__f'))
        start=text.index('def __local')
        for spelling in ['__local()','__alias()']:
            self.assertEqual(self.address(b,self.calls(b,spelling)[0]['target']),('app.py',[start,start+19],'__local'))
        # Module import names without dots mangle; dotted module paths do not.
        b, _ = self.read({'_C__dep.py':'def run(): pass\n', '__dep/__init__.py':'',
            '__dep/sub.py':'def run(): pass\n', 'app.py':
            'class C:\n    import __dep as __one\n    __one.run()\n    import __dep.sub as __two\n    __two.run()\n'})
        self.assertEqual(self.address(b,self.calls(b,'__one.run()')[0]['target']),('_C__dep.py',[0,15],'run'))
        self.assertEqual(self.address(b,self.calls(b,'__two.run()')[0]['target']),('__dep/sub.py',[0,15],'run'))

    def test_class_alias_reuse_and_work_bound(self):
        counts=[]
        for size in [4,8,12]:
            for branch in ['x{k} = x{p} if flag else x{p}', 'x{k} = x{p} if flag else b']:
                text='def a(): pass\ndef b(): pass\nclass C:\n    x0 = a\n'
                text+=''.join('    '+branch.format(k=k,p=k-1)+'\n' for k in range(1,size+1))
                text+=f'    x{size}()\n'
                entries=[('app.py','APPLICATION',text.encode())]
                native=NativeIndex('work-control',capture('work-control',entries),c.provider_context(None))
                started=time.perf_counter_ns()
                native.solve()
                source,call=native.calls[0];scope=native.indices[source.record['id']].at[call]
                value=native.expression(call.func,scope)
                expected={c.entity_identity(source.record['id'],'EXECUTABLE',[0,13])}
                if branch.endswith('else b'):
                    expected.add(c.entity_identity(source.record['id'],'EXECUTABLE',[14,27]))
                self.assertEqual(value.known,expected)
                self.assertFalse(value.causes)
                self.assertLessEqual(native.read_work,32*(size+1))
                self.assertGreater(native.read_cache_hits,0)
                counts.append({'size':size,'branch':branch,'read_work':native.read_work,
                    'cache_hits':native.read_cache_hits,'elapsed_microseconds':(time.perf_counter_ns()-started)//1000})
                # Exercise deterministic exhaustion with retained known values,
                # then fresh revision recovery; no stale limited cache survives.
                native.read_budget=1;native.invalidate_reads()
                limited=native.expression(call.func,scope)
                self.assertTrue(expected.issubset(limited.known))
                self.assertIn('CLASS_BINDING_WORK_BOUND',limited.causes)
                self.assertTrue(any('CLASS_BINDING_WORK_BOUND' in x for x in native.limits))
                native.read_budget=4096;native.invalidate_reads()
                self.assertEqual(native.expression(call.func,scope),value)
                if size == 12:
                    self.read({'app.py':text})
        b,_=self.read({'app.py':'def f(): pass\nclass C:\n    for _ in (0,1):\n        f()\n        f=f if flag else f\n'})
        call,=self.calls(b,'f()')
        self.assertTrue(call['unknown_remainder'])
        self.assertIn(('app.py',[0,13],'f'),[self.address(b,r) for r in call['candidates']])
        self.observations.append({'case':'class_alias_deterministic_work','rows':counts,
            'per_outer_read_budget':4096,'forced_budget':1,'limited_candidates_retained':True,'revision_recovery':True})

    def test_purpose_merge_and_compound_guard(self):
        dep = 'def run(): pass\n'
        cases = [
            ('from typing import TYPE_CHECKING\nfrom dep import run\nif TYPE_CHECKING:\n    from dep import run\nrun()\n', 'UNCONDITIONAL', 'UNKNOWN'),
            ('from typing import TYPE_CHECKING\nif TYPE_CHECKING:\n    from dep import run\nif TYPE_CHECKING and flag:\n    run()\n', 'TYPE_CONDITION_UNKNOWN', 'UNKNOWN'),
            ('from typing import TYPE_CHECKING\nfrom dep import run\nif TYPE_CHECKING:\n    run()\n', 'TYPE_CHECKING', 'TYPE_ONLY'),
            ('from dep import run\nrun()\n', 'UNCONDITIONAL', 'RUNTIME'),
            ('from typing import TYPE_CHECKING\nif TYPE_CHECKING:\n    from dep import run\nrun()\n', 'UNCONDITIONAL', 'TYPE_ONLY')]
        for text, guard, purpose in cases:
            with self.subTest(purpose=purpose, guard=guard):
                b, _ = self.read({'app.py': text, 'dep.py': dep})
                call, = self.calls(b, 'run()')
                self.assertEqual((call['guard'], call['type_purpose']), (guard, purpose))
        b, _ = self.read({'app.py': 'from typing import TYPE_CHECKING\nif TYPE_CHECKING:\n    import missing\nmissing.run()\n'})
        call, = self.calls(b, 'missing.run()')
        self.assertEqual((call['guard'], call['type_purpose'], call['unknown_remainder']),
                         ('UNCONDITIONAL', 'TYPE_ONLY', True))
        # Provider presence and export availability are orthogonal to purpose.
        # Include provisional propagation through a local module, missing
        # exports, and mixed runtime/type-only bindings for the same module.
        for provider in [None, '', 'def run(): pass\n']:
            for guard, expected_purpose in [('runtime', 'RUNTIME'), ('typed', 'TYPE_ONLY'), ('mixed', 'UNKNOWN')]:
                prefix = 'from typing import TYPE_CHECKING\n'
                if guard in {'runtime', 'mixed'}: prefix += 'import dep\n'
                if guard in {'typed', 'mixed'}: prefix += 'if TYPE_CHECKING:\n    import dep\n'
                files = {'app.py': prefix + 'dep.run()\n'}
                if provider is not None: files['dep.py'] = provider
                with self.subTest(provider=provider, binding_purpose=guard):
                    b, _ = self.read(files)
                    call, = self.calls(b, 'dep.run()')
                    self.assertEqual(call['type_purpose'], expected_purpose)
                    # A conditional-only import does not prove availability at
                    # an eager module read; its type purpose remains separate.
                    self.assertEqual(call['unknown_remainder'], provider in {None, ''} or guard=='typed')
                    if provider and guard=='typed':
                        self.assertEqual([self.address(b,r) for r in call['candidates']], [('dep.py',[0,15],'run')])

    def test_parent_packages_roots_and_namespaces(self):
        app = 'from pkg.sub import run\nrun()\n'
        dep = 'def run(): pass\n'
        b, _ = self.read({'app.py': app, 'pkg.py': 'VALUE=1\n', 'pkg/sub.py': dep})
        self.assertTrue(all(r['unknown_remainder'] and 'target' not in r for r in b['relations']))
        ctx = {'roots': ['first', 'second', '.'], 'precedence': 'ORDERED', 'unavailable': []}
        b, _ = self.read({'app.py': app, 'first/pkg/__init__.py': '', 'second/pkg/sub.py': dep}, ctx)
        self.assertNotIn('target', self.calls(b, 'run()')[0])
        b, _ = self.read({'app.py': app, 'first/pkg/__init__.py': '', 'second/pkg/sub.py': dep},
                         dict(ctx, precedence='UNKNOWN'))
        call, = self.calls(b, 'run()')
        self.assertNotIn('target', call)
        self.assertEqual(call['candidates'], [])
        self.assertTrue(call['unknown_remainder'])
        # Namespace portions can supply disjoint children across roots.
        b, _ = self.read({'app.py': app, 'first/pkg/other.py': '', 'second/pkg/sub.py': dep}, ctx)
        self.assertEqual(self.address(b, self.calls(b, 'run()')[0]['target'])[0], 'second/pkg/sub.py')
        b, _ = self.read({'app.py': app, 'first/pkg/other.py': '', 'second/pkg/sub.py': dep},
                         dict(ctx, precedence='UNKNOWN'))
        self.assertEqual(self.address(b, self.calls(b, 'run()')[0]['target'])[0], 'second/pkg/sub.py')
        b, _ = self.read({'app.py': app, 'first/pkg/__init__.py': '', 'first/pkg/sub.py': dep,
                         'second/pkg/sub.py': dep}, ctx)
        self.assertEqual(self.address(b, self.calls(b, 'run()')[0]['target'])[0], 'first/pkg/sub.py')
        ctx['unavailable'] = [{'root': 'first', 'module': 'pkg', 'cause': 'UNREADABLE_CAPTURE'}]
        b, _ = self.read({'app.py': app, 'second/pkg/sub.py': dep}, ctx)
        self.assertTrue(self.calls(b, 'run()')[0]['unknown_remainder'])
        ctx['precedence'] = 'UNKNOWN'
        b, _ = self.read({'app.py': app, 'second/pkg/sub.py': dep}, ctx)
        call, = self.calls(b, 'run()')
        self.assertTrue(call['unknown_remainder'])
        self.assertEqual(self.address(b, call['candidates'][0])[0], 'second/pkg/sub.py')
        for initializer in ['__path__ = supplied\n', '__path__.insert(0, supplied)\n',
                            'parts = __path__\nmutate(parts)\n',
                            '__spec__.submodule_search_locations.insert(0, supplied)\n',
                            'exec(opaque)\n']:
            with self.subTest(package_effect=initializer):
                b, _ = self.read({'app.py': app, 'pkg/__init__.py': initializer, 'pkg/sub.py': dep})
                call, = self.calls(b, 'run()')
                self.assertTrue(call['unknown_remainder'])
                self.assertIn('DYNAMIC_PACKAGE_PATH', call['cause'])
                self.assertEqual(self.address(b, call['candidates'][0])[0], 'pkg/sub.py')
        b, _ = self.read({'app.py': app, 'pkg/__init__.py': 'def change(__path__):\n    __path__.clear()\n', 'pkg/sub.py': dep})
        self.assertEqual(self.calls(b, 'run()')[0]['status'], 'RESOLVED_LOCAL')

    def test_source_less_namespace_provider_contract(self):
        source = {'app.py': 'from ns import mod\nmod.f()\n', 'ns/mod.py': 'def f(): pass\n'}
        b, expected = self.read(source)
        self.assertEqual(len(b['relations']), 3)
        self.assertEqual(len(b['entities']), 3)  # Two physical MODULEs and authored f.
        self.assertTrue(all(r['status'] == 'RESOLVED_LOCAL' for r in b['relations']))
        namespace, = [p for p in b['build_units'][0]['provider_symbols'] if p['kind'] == 'NAMESPACE']
        child = next(f for f in b['source_files'] if f['path'] == 'ns/mod.py')
        build = b['build_units'][0]['id']
        portions = [{'root': '.', 'source_root_id': c.identity('root', build_id=build, logical_root='.'),
                     'file_ids': [child['id']], 'unavailable': []}]
        self.assertEqual(namespace, {'id': c.identity('provider', input_id=build, name='ns', kind='NAMESPACE', portions=portions),
            'input_id': build, 'name': 'ns', 'kind': 'NAMESPACE', 'locality': 'LOCAL', 'availability': 'AVAILABLE', 'portions': portions})
        selection = next(r for r in b['relations'] if r['subrole'] == 'MODULE_SELECTION')
        export = next(r for r in b['relations'] if r['subrole'] == 'EXPORT_LOOKUP')
        self.assertEqual(selection['target'], c.target(namespace['id'], 'PROVIDER_SYMBOL'))
        self.assertEqual(self.address(b, export['target']), ('ns/mod.py', [0, 14], 'ns.mod'))
        self.assertEqual(self.address(b, self.calls(b, 'mod.f()')[0]['target']), ('ns/mod.py', [0, 13], 'f'))
        self.assertEqual(selection['route'], 'DIRECT_SUBMODULE')
        reordered, _ = analyze('review-witness', [(p,'APPLICATION',text.encode()) for p,text in reversed(list(source.items()))])
        self.assertEqual(c.canonical(b), c.canonical(reordered))
        for label, changed in [
            ('direct', {'app.py':'import ns.mod as mod\nmod.f()\n','ns/mod.py':'def f(): pass\n'}),
            ('alias', {'app.py':'from ns import mod as alias\nsaved = alias.f\nsaved()\n','ns/mod.py':'def f(): pass\n'}),
            ('relative', {'ns/use.py':'from . import mod\nmod.f()\n','ns/mod.py':'def f(): pass\n'}),
            ('nested', {'app.py':'from ns.inner import mod\nmod.f()\n','ns/inner/mod.py':'def f(): pass\n'}),
            ('qualified', {'app.py':'import ns.mod\nns.mod.f()\n','ns/mod.py':'def f(): pass\n'})]:
            with self.subTest(case=label):
                got,_=self.read(changed)
                self.assertTrue(all(r['status']=='RESOLVED_LOCAL' for r in got['relations']))
                if label=='direct': self.assertEqual(len(got['relations']),2)
        ctx={'roots':['first','second','.'],'precedence':'ORDERED','unavailable':[]}
        split={'app.py':source['app.py'],'first/ns/other.py':'','second/ns/mod.py':source['ns/mod.py']}
        for order in ['ORDERED','UNKNOWN']:
            got,_=self.read(split,dict(ctx,precedence=order))
            ns=next(p for p in got['build_units'][0]['provider_symbols'] if p['name']=='ns')
            self.assertEqual([p['root'] for p in ns['portions']],['first','second'])
            self.assertEqual(self.address(got,self.calls(got,'mod.f()')[0]['target'])[0],'second/ns/mod.py')
        got,_=self.read(split,dict(ctx,roots=list(reversed(ctx['roots'])),precedence='UNKNOWN'))
        self.assertEqual(next(p for p in got['build_units'][0]['provider_symbols'] if p['name']=='ns')['id'],ns['id'])
        competing=split|{'first/ns/mod.py':source['ns/mod.py']}
        got,_=self.read(competing,dict(ctx,precedence='UNKNOWN'))
        call,=self.calls(got,'mod.f()')
        self.assertEqual(call['status'],'AMBIGUOUS'); self.assertFalse(call['unknown_remainder'])
        self.assertEqual({self.address(got,r)[0] for r in call['candidates']},{'first/ns/mod.py','second/ns/mod.py'})
        for blocker in ['first/ns.py','first/ns/__init__.py']:
            got,_=self.read(split|{blocker:''},ctx)
            self.assertEqual(self.calls(got,'mod.f()')[0]['candidates'],[])
            self.assertNotIn('target',self.calls(got,'mod.f()')[0])
        unavailable=dict(ctx,unavailable=[{'root':'first','module':'ns','cause':'UNREADABLE_CAPTURE'}])
        for order in ['ORDERED','UNKNOWN']:
            got,_=self.read({'app.py':source['app.py'],'second/ns/mod.py':source['ns/mod.py']},dict(unavailable,precedence=order))
            call,=self.calls(got,'mod.f()')
            self.assertTrue(call['unknown_remainder']); self.assertNotIn('target',call)
            self.assertEqual(len(call['candidates']),int(order=='UNKNOWN'))
        for text in ['import ns\nns.__path__ = opaque\nfrom ns import mod\nmod.f()\n',
                     'import ns\nalias=ns\nalias.mod=opaque\nfrom ns import mod\nmod.f()\n']:
            got,_=self.read(source|{'app.py':text})
            self.assertTrue(self.calls(got,'mod.f()')[0]['unknown_remainder'])
            self.assertEqual(len(self.calls(got,'mod.f()')[0]['candidates']),1)
        got,_=self.read(source|{'app.py':'from ns import *\n'})
        star,=[r for r in got['relations'] if 'export_names' in r]
        self.assertEqual(star['export_names'],[]); self.assertFalse(star['export_complete'])
        got,_=self.read(source|{'app.py':'import ns.mod\nfrom ns import *\nmod.f()\n'})
        star,=[r for r in got['relations'] if 'export_names' in r]
        self.assertEqual(star['export_names'],['mod']); self.assertFalse(star['export_complete'])
        for label, change in [('forged-portion', lambda p:p['portions'][0]['file_ids'].clear()),
                              ('conflicting-root',lambda p:p['portions'][0].update(root='invented'))]:
            wrong=copy.deepcopy(b); p=next(p for p in wrong['build_units'][0]['provider_symbols'] if p['kind']=='NAMESPACE'); change(p)
            with self.subTest(case=label),self.assertRaisesRegex(c.CoreError,'namespace portion'):
                c.read_neutral(c.canonical(wrong),expected)
        wrong=copy.deepcopy(b)
        call=next(r for r in wrong['relations'] if r['question']=='CALLABLE_DECLARATION'); call['target']=selection['target']
        with self.assertRaisesRegex(c.CoreError,'noncallable target'): c.read_neutral(c.canonical(wrong),expected)
        wrong=copy.deepcopy(b); wrong['analysis']['implementation']=c.EFFICIENCY_IMPLEMENTATION
        with self.assertRaisesRegex(c.CoreError,'common schema'): c.read_neutral(c.canonical(wrong))
        wrong=copy.deepcopy(b); wrong['build_units'][0]['provider_symbols']=[]
        with self.assertRaisesRegex(c.CoreError,'dangling target'): c.read_neutral(c.canonical(wrong),expected)
        kinds,kind_expected=self.read({'app.py':'import ns\nclass C(ns):\n    field = ns()\n','ns/mod.py':source['ns/mod.py']})
        nsref=c.target(next(p['id'] for p in kinds['build_units'][0]['provider_symbols'] if p['kind']=='NAMESPACE'),'PROVIDER_SYMBOL')
        for question,predicate in [('BASE_DECLARATION','nonclass base'),('MODEL_RELATION_TARGET','nonmodel target')]:
            wrong=copy.deepcopy(kinds); row=next(r for r in wrong['relations'] if r['question']==question)
            row.update(target=nsref,candidates=[],status='RESOLVED_LOCAL',unknown_remainder=False,
                       completeness='COMPLETE_WITHIN_CONTEXT',cause='')
            with self.subTest(question=question),self.assertRaisesRegex(c.CoreError,predicate):
                c.read_neutral(c.canonical(wrong),kind_expected)
        self.observations.append({'case':'F02_NAMESPACE_PORTIONS_IMPORTS_ALIASES_MASKING_UNAVAILABLE_STARS_AND_WRONG_KIND','reader_status':'PASS'})

    def test_export_aliases_escapes_and_downstream_obligations(self):
        for effect in ["globals()['__all__']=['g']\n", "locals()['__all__']=['g']\n",
                       "import sys\nsys.modules[__name__].__all__=['g']\n"]:
            b, _ = self.read({'dep.py': "def f(): pass\ndef g(): pass\n__all__=['f']\n"+effect,
                'facade.py': 'from dep import *\n', 'app.py': 'from facade import *\ng()\n',
                'named.py': 'from dep import g\ng()\n',
                'clean.py': "def f(): pass\n__all__=['f']\n", 'clean_user.py': 'from clean import *\nf()\n'})
            stars = [r for r in b['relations'] if 'export_names' in r]
            self.assertEqual(len(stars), 3)
            for star in stars:
                clean = star['provider_name']=='clean'
                self.assertEqual(star['export_complete'], clean)
                names = ['f','g','sys'] if effect.startswith('import sys') else ['f','g']
                self.assertEqual(star['export_names'], ['f'] if clean else names)
                rows=[r for r in b['relations'] if r['site']['id']==star['site']['id']]
                self.assertEqual({(r['subrole'],r['export_name']) for r in rows},
                    {('MODULE_SELECTION','')} | {('EXPORT_LOOKUP',n) for n in (['f'] if clean else names)})
            for call in self.calls(b, 'g()'):
                self.assertTrue(call['unknown_remainder'])
                self.assertEqual([self.address(b,r) for r in call['candidates']], [('dep.py',[14,27],'g')])
        for patch in ['import dep\ndep.__all__=replacement\n', 'import dep\nsetattr(dep,"__all__",replacement)\n']:
            b,_=self.read({'dep.py':"def f(): pass\ndef g(): pass\n__all__=['f']\n",'patch.py':patch,
                          'app.py':'from dep import *\ng()\n'})
            star,=[r for r in b['relations'] if 'export_names' in r]
            self.assertEqual((star['export_names'],star['export_complete']),(['f','g'],False))
        for alias in ["names=['f']\n__all__=names\nnames.append('g')\n",
                      "__all__=['f']\nnames=__all__\nnames.append('g')\n",
                      "names=['f']\n__all__=names\nnames += ['g']\n",
                      "names=['f']\n__all__=names\nexternal(names)\n"]:
            with self.subTest(alias=alias):
                b, _ = self.read({'dep.py': 'def f(): pass\ndef g(): pass\n' + alias,
                    'facade.py': 'from dep import *\n', 'app.py': 'from facade import *\ng()\n'})
                stars = [r for r in b['relations'] if 'export_names' in r]
                self.assertEqual(len(stars), 2)
                for star in stars:
                    self.assertFalse(star['export_complete'])
                    self.assertEqual(star['export_names'], ['f', 'g', 'names'])
                    rows = [r for r in b['relations'] if r['site']['id'] == star['site']['id']]
                    self.assertEqual(len(rows), 4)  # one provider + three named requests
                    self.assertEqual({r['export_name'] for r in rows}, {'', 'f', 'g', 'names'})
                call, = self.calls(b, 'g()')
                self.assertTrue(call['unknown_remainder'])
                self.assertEqual(self.address(b, call['candidates'][0])[0], 'dep.py')
        b, _ = self.read({'dep.py': "def f(): pass\n__all__=['f']\n", 'app.py': 'from dep import *\nf()\n'})
        self.assertTrue(next(r for r in b['relations'] if 'export_names' in r)['export_complete'])

    def test_derived_metadata_never_becomes_supplied_authority(self):
        model = 'from django.db import models\nclass A(models.Model): pass\nclass B(models.Model):\n    relation=models.ForeignKey("wrong.A")\n'
        for config, exact in [
            ('from django.apps import AppConfig\nclass Config(AppConfig):\n    name="pkg"\n    label="wrong"\n', True),
            ('from django.apps import AppConfig\nAppConfig=replacement\nclass Config(AppConfig):\n    name="pkg"\n    label="wrong"\n', False),
            ('if flag:\n    from django.apps import AppConfig\nclass Config(AppConfig):\n    name="pkg"\n    label="wrong"\n', False),
            ('SOME_APPS=["pkg"]\n', False)]:
            files = {'pkg/__init__.py': '', 'pkg/apps.py': config, 'pkg/models.py': model}
            src = capture('review-witness', [(p, 'APPLICATION', s.encode()) for p, s in files.items()])
            ctx, fw, evidence = snapshot.static_context(src, ['.'])
            self.assertEqual(fw['apps'], [])
            self.assertEqual(evidence['policy'], snapshot.CONTEXT_POLICY)
            b, _ = self.read(files, ctx, fw)
            relation, = [r for r in b['relations'] if r['question'] == 'MODEL_RELATION_TARGET']
            self.assertEqual(relation['status'] == 'RESOLVED_LOCAL', exact)
            if exact:
                self.assertEqual(self.address(b, relation['target'])[2], 'A')
        b, _ = self.read({'pkg/apps.py': 'from django.apps import AppConfig as AC\nclass Config(AC):\n    name="pkg"\n',
                          'pkg/models.py': model.replace('wrong.A', 'pkg.A')})
        self.assertEqual(next(r for r in b['relations'] if r['question'] == 'MODEL_RELATION_TARGET')['status'], 'RESOLVED_LOCAL')
        b, _ = self.read({'pkg/apps.py': 'from django.apps import AppConfig as AC\nclass Config(AC):\n    name="pkg"\n    label="wrong"\nclass Other(AC):\n    name="pkg"\n    label="different"\n',
                          'pkg/models.py': model})
        self.assertNotEqual(next(r for r in b['relations'] if r['question'] == 'MODEL_RELATION_TARGET')['status'], 'RESOLVED_LOCAL')

    def test_required_callee_component_oracle(self):
        b, expected = self.read({'app.py': 'def f(): pass\nf()\n'})
        self.assertEqual(b['invocation_sites'][0]['callee_span'], [14, 15])
        for span, error in [([14, 14], 'callee extent'), ([15, 16], 'independent callee')]:
            wrong = copy.deepcopy(b)
            wrong['invocation_sites'][0]['callee_span'] = span
            with self.assertRaisesRegex(c.CoreError, error):
                c.read_neutral(c.canonical(wrong), expected)
        self.assertEqual(c.read_neutral(c.canonical(b))[1]['independent_source_census'], 'NOT_SUPPLIED')

    def test_controlled_request_json_and_ast_limits(self):
        for i, raw in enumerate([b'[]', b'[' * 1200 + b'0' + b']' * 1200, b'9' * 5000]):
            request = self.artifacts / f'malformed-{i}.json'
            request.write_bytes(raw)
            stderr = io.StringIO()
            with redirect_stderr(stderr):
                result = cli.main(['--input', str(request), '--output', str(self.artifacts / f'bad-{i}')])
            self.assertEqual(result, 1)
            self.assertIn('FAILED:', stderr.getvalue())
            self.assertFalse((self.artifacts / f'bad-{i}').exists())
        # Mode-specific preflight: malformed requests must not reach Git/source
        # work, staging, failure-inventory publication, or an existing package.
        cap = c.capacity_config().record()
        pins = {'object_store': str(self.artifacts), 'commit': '1' * 40, 'tree': '2' * 40}
        git = dict(pins, files=[{'path': 'a.py', 'role': 'APPLICATION'}])
        spec = dict(pins, roots=['.'], exclude_prefixes=[], policy=snapshot.POLICY)
        prepared = {'inventory': 'unused.json', 'inventory_sha256': '0' * 64, 'raw_directory': 'unused'}
        cases = [({}, ['--inventory-snapshot'], 'snapshot inventory requires'),
                 ({'repository': 'audit:bad-git', 'git': {}}, [], 'raw-Git git requires')]
        for value in ([], {}, 'wrong'):
            cases.append(({'snapshot': value}, ['--inventory-snapshot'], 'snapshot descriptor requires'))
        for field, value, message in [('object_store', [], 'snapshot.object_store'),
                ('commit', 7, 'snapshot commit/tree'), ('roots', {}, 'provider roots'),
                ('tree_proof', [], 'snapshot.tree_proof')]:
            cases.append(({'snapshot': dict(spec, **{field: value})}, ['--inventory-snapshot'], message))
        for value in ([], 'wrong'):
            cases.append(({'repository': 'bad', 'git': value}, [], 'raw-Git git requires'))
        for field, value, message in [('files', {}, 'git.files must'), ('files', [], 'git.files must'),
                ('files', [[]], 'git.files[] requires'), ('files', [{'role': 'APPLICATION'}], 'git.files[] requires'),
                ('files', [{'path': [], 'role': 'APPLICATION'}], 'git.files[].path'),
                ('files', [{'path': 'a.py', 'role': []}], 'git.files[].role'),
                ('files', [{'path': 'a.py', 'role': 'APPLICATION', 'byte_length': True}], 'git.files[].byte_length'),
                ('object_store', [], 'git.object_store'), ('tree', [], 'git.commit/tree')]:
            cases.append(({'repository': 'bad', 'git': dict(git, **{field: value})}, [], message))
        cases.append(({'repository': [], 'git': git}, [], 'raw-Git repository'))
        cases.append(({}, ['--prepare-snapshot'], 'snapshot preparation fields'))
        for field, value, message in [('roots', {}, 'provider roots'), ('exclude_prefixes', {}, 'snapshot.exclude_prefixes'),
                ('tree_proof', False, 'snapshot.tree_proof')]:
            cases.append(({'repository': 'bad', 'capacity': cap, 'snapshot': dict(spec, **{field: value})},
                          ['--prepare-snapshot'], message))
        cases.append(({'repository': 'bad', 'capacity': cap, 'snapshot': []}, ['--prepare-snapshot'], 'snapshot descriptor requires'))
        cases.append(({'prepared_snapshot': {}}, [], 'prepared request fields'))
        cases.append(({'repository': 'bad', 'capacity': cap, 'prepared_snapshot': []}, [], 'prepared inventory descriptor'))
        for field, value in [('inventory', []), ('raw_directory', False), ('inventory_sha256', 7)]:
            cases.append(({'repository': 'bad', 'capacity': cap, 'prepared_snapshot': dict(prepared, **{field: value})},
                          [], 'prepared inventory descriptor fields'))
        proof_path = self.artifacts / 'malformed-proof.json'
        proof_path.write_bytes(b'{}')
        cases.append(({'repository': 'bad', 'capacity': cap, 'snapshot': dict(spec, tree_proof=str(proof_path))},
                      ['--prepare-snapshot'], 'snapshot proof requires'))
        cases.append(({'repository': 'bad', 'capacity': cap, 'prepared_snapshot': dict(prepared,
                      inventory=str(proof_path), inventory_sha256=c.digest(b'{}'))}, [], 'prepared inventory fields'))
        for i, (value, flags, message) in enumerate(cases):
            request = self.artifacts / f'mode-{i}.json'
            request.write_bytes(c.canonical(value))
            parent = self.artifacts / f'preflight-{i}'
            parent.mkdir()
            args = ['--input', str(request), '--output', str(parent / 'package'), *flags]
            with self.subTest(case=i), patch('m2m_python_parser.git_intake.GitReader', side_effect=AssertionError('Git preflight bypassed')), \
                    patch.object(snapshot, 'GitReader', side_effect=AssertionError('snapshot preflight bypassed')), \
                    patch.object(cli, 'analyze', side_effect=AssertionError('source preflight bypassed')):
                stderr = io.StringIO()
                with redirect_stderr(stderr):
                    self.assertEqual(cli.main(args), 1)
                self.assertIn(message, stderr.getvalue())
            result = subprocess.run([sys.executable, '-I', '-B', str(ROOT / 'wp1.py'), *args],
                                    cwd=self.artifacts, capture_output=True, timeout=30)
            self.assertEqual(result.returncode, 1, result.stderr)
            self.assertTrue(result.stderr.startswith(b'FAILED: '), result.stderr)
            self.assertIn(message.encode(), result.stderr)
            self.assertNotIn(b'Traceback', result.stderr)
            self.assertEqual(result.stdout, b'')
            self.assertEqual(list(parent.iterdir()), [])
        good, expectations = analyze('preserved-preflight', [('a.py', 'APPLICATION', b'def keep(): pass\nkeep()\n')])
        destination = self.artifacts / 'preserved-preflight'
        cli.publish(good, destination, expectations)
        saved = {p.name: p.read_bytes() for p in destination.iterdir()}
        for i in (0, 1):
            _, flags, message = cases[i]
            result = subprocess.run([sys.executable, '-I', '-B', str(ROOT / 'wp1.py'), '--input',
                str(self.artifacts / f'mode-{i}.json'), '--output', str(destination), *flags], capture_output=True, timeout=30)
            self.assertEqual(result.returncode, 1)
            self.assertIn(message.encode(), result.stderr)
            self.assertNotIn(b'Traceback', result.stderr)
            self.assertEqual({p.name: p.read_bytes() for p in destination.iterdir()}, saved)
        self.assertEqual(c.read_neutral_package(destination)[1]['status'], 'VALID')
        self.observations.append({'case': 'MALFORMED_MODE_PREFLIGHT', 'rows': len(cases), 'reader_status': 'PASS'})
        text = 'value=' + '+'.join(['1'] * 1200) + '\n'
        b, _ = self.read({'deep.py': text, 'ordinary.py': 'def ok(): pass\nok()\n'})
        deep = next(f for f in b['source_files'] if f['path'] == 'deep.py')
        self.assertEqual((deep['parse_status'], deep['cause']), ('UNSUPPORTED', 'PARSED_AST_ANALYSIS_DEPTH_200'))
        self.assertEqual(base64.b64decode(deep['bytes_base64']), text.encode())
        self.assertEqual(self.calls(b, 'ok()')[0]['status'], 'RESOLVED_LOCAL')

    def test_bounded_dynamic_namespace_writes_and_shadowing(self):
        for prefix, mutation, affected in [
            ('', "locals()['run']=replacement\n", True),
            ('import sys\n', 'sys.modules[__name__].run=replacement\n', True),
            ('import sys\nsys=replacement\n', 'sys.modules[__name__].run=replacement\n', False),
            ('locals=replacement\n', "locals()['run']=replacement\n", False),
            ('', "def f():\n    locals()['run']=replacement\n", False),
            ('', "class C:\n    locals()['run']=replacement\n", False),
            ('', "globals()['run']=replacement\n", True),
            ('import sys\n', "setattr(sys.modules[__name__], 'run', replacement)\n", True),
            ('globals = replacement\n', "globals()['run']=replacement\n", False),
            ('import sys\nsetattr=replacement\n', "setattr(sys.modules[__name__], 'run', replacement)\n", False),
            ('import sys\nsys=replacement\n', "setattr(sys.modules[__name__], 'run', replacement)\n", False),
            ('', 'other.run=replacement\n', False)]:
            with self.subTest(prefix=prefix, mutation=mutation):
                b, _ = self.read({'dep.py': prefix + 'def run(): pass\n' + mutation,
                                  'app.py': 'from dep import run\nrun()\n'})
                call, = self.calls(b, 'run()')
                self.assertEqual(call['unknown_remainder'], affected)
                self.assertEqual(self.address(b, call['candidates'][0] if affected else call['target'])[2], 'run')
        for patch, affected in [('import dep\nsetattr(dep,"run",replacement)\n',True),
                ('import dep\nsetattr=replacement\nsetattr(dep,"run",replacement)\n',False),
                ('dep=replacement\nsetattr(dep,"run",replacement)\n',False),
                ('import dep\nsetattr(dep,name,replacement)\n',False)]:
            b, _ = self.read({'dep.py':'def run(): pass\n','patch.py':patch,'app.py':'from dep import run\nrun()\n'})
            call, = self.calls(b,'run()')
            self.assertEqual(call['unknown_remainder'],affected)
            self.assertEqual(self.address(b,call['candidates'][0] if affected else call['target']),('dep.py',[0,15],'run'))
