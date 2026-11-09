"""Source-based meaning oracles. No Adapter or method-result claim."""
import copy
import json
from pathlib import Path
import sys

ROOT = Path(__file__).resolve().parents[1]

def assert_fixture(name, bundle):
    rows = bundle['records']
    by_id = {r['id']: r for r in rows}
    decls = [r for r in rows if r['family'] == 'declaration']
    occs = [r for r in rows if r['family'] == 'occurrence']
    def data(ref): return by_id[ref['id']]['data']
    def text(r):
        import base64
        d = r['data']; s = d['span']
        b = base64.b64decode(data(d['file'])['content_base64'])
        return b[s['start']:s['end']].decode()
    def named(n):
        found = [r for r in decls if r['data'].get('name') == n]
        assert len(found) == 1, (n, len(found))
        return found[0]['data']
    if name.startswith('repair-'):
        from assert_repair_fixture import check, omission_control
        check(name,bundle)
        if name == 'repair-semantic': omission_control(bundle)
    elif name == 'homebox-losses':
        from assert_homebox_witness import check
        check(bundle)
    elif name == 'positive':
        assert bundle['analysis']['semantic_status'] == 'COMPLETE', 'positive must be genuinely COMPLETE'
        expected = json.loads((ROOT/'tests/expected/positive.json').read_text())
        for n, e in expected['declarations'].items():
            d = named(n); owner = data(d['owner'])
            assert d['kind'] == e['kind']
            assert data(d['file'])['path'] == e['path']
            assert [d['span']['start'], d['span']['end']] == e['span']
            assert owner.get('name') == e['owner'] or owner.get('import_path') == e['owner']
        calls = sorted((r['data'] for r in occs if r['data']['kind'] == 'CALL'), key=lambda d: d['span']['start'])
        assert len(calls) == 2, 'source-derived two-call expectation'
        for d, e in zip(calls, expected['calls']):
            assert [d['span']['start'], d['span']['end']] == e['span']
            assert data(d['file'])['path'] == e['path']
            assert data(d['owner'])['name'] == e['owner']
            assert d['binding']['status'] == 'BOUND'
            assert data(d['binding']['target'])['name'] == e['target'], 'wrong existing target'
            assert d['dispatch'] == e['dispatch']
        assert data(named('r')['owner'])['name'] == 'Use'
    elif name == 'hammond-losses':
        assert bundle['analysis']['semantic_status'] == 'COMPLETE'
        fields=[r for r in decls if r['data']['kind']=='FIELD']
        assert len(fields)==4, 'Value and three source-written embedded fields'
        for owner,spelling in [('User','Base'),('Pointer','*Base')]:
            field=next(r for r in fields if data(r['data']['owner']).get('name')==owner)
            assert text(field)==spelling and field['data']['name']=='Base'
            assert field['data']['type_status']=='KNOWN'
        promoted=next(r['data'] for r in occs if r['data']['kind']=='ACCESS' and text(r)=='u.Value')
        assert data(promoted['target'])['name']=='Value' and promoted['access_path']==[0,0]
        embedded_key=next(r['data'] for r in occs if r['data']['kind']=='IDENTIFIER' and r['data']['source_text']=='User' and r['data'].get('binding',{}).get('scope')=='LOCAL' and data(r['data']['binding']).get('kind')=='FIELD' and data(r['data']['owner']).get('name')=='Copy')
        conversions={text(r):r['data'] for r in occs if r['data']['kind']=='CONVERSION'}
        assert set(conversions)=={'[]rune("abc")','[]byte(s)'}
        for spelling,d in conversions.items():
            target=data(d['target'])
            assert target['kind']=='ANONYMOUS_TYPE' and target['type_status']=='KNOWN'
            assert target['type_text']==('[]rune' if spelling.startswith('[]rune') else '[]byte')
            assert target['owner']==d['owner']
        initializer=next(r['data'] for r in decls if r['data']['kind']=='INITIALIZER')
        assert initializer['initializer_order_status']=='KNOWN' and initializer['initializer_order']==0
        from collections import Counter
        assert Counter(r['data']['kind'] for r in decls)=={
            'DEFINED_TYPE':3,'FIELD':4,'METHOD':1,'PARAMETER':3,'RESULT':3,
            'FUNCTION':2,'ANONYMOUS_TYPE':4,'GLOBAL_VAR':1,'INITIALIZER':1}, 'Source count includes receiver, unnamed results, interface and struct literals, and two conversion types'
    elif name == 'partial':
        d = named('x')
        assert d['type_status'] == 'UNAVAILABLE' and d['type_origin'] == 'INFERRED'
        assert 'type_text' not in d and 'inferred_type_text' not in d and d['diagnostic_refs']
        sites = [r for r in occs if r['data']['kind'] == 'UNCLASSIFIED_APPLICATION']
        assert len(sites) == 1 and text(sites[0]) == 'Missing(1)'
        assert sites[0]['data']['diagnostic_refs']
        assert not {'binding', 'target', 'dispatch', 'call_mode', 'selection'} & sites[0]['data'].keys()
        assert bundle['analysis']['semantic_status'] == 'PARTIAL'
    elif name == 'classification':
        sites = {text(r): r['data'] for r in occs if r['data']['kind'] in {'CALL', 'CONVERSION', 'UNCLASSIFIED_APPLICATION'}}
        assert sites['T(1)']['kind'] == 'CONVERSION'
        assert data(sites['T(1)']['target'])['name'] == 'T'
        assert data(sites['G(1)']['binding']['target'])['name'] == 'G'
        assert sites['f(1)']['kind'] == 'CALL' and sites['f(1)']['binding']['status'] == 'DYNAMIC'
    elif name == 'initializers':
        regions = [r for r in decls if r['data']['kind'] == 'INITIALIZER']
        assert len(regions) == 4
        mapping = {tuple(data(ref)['name'] for ref in r['data']['initializes']): r for r in regions}
        for n, order in [('a', 0), ('b', 2), ('c', 1)]:
            d = mapping[(n,)]['data']
            assert d['initializer_order_status'] == 'KNOWN' and d['initializer_order'] == order
        pair = mapping[('x', 'y')]
        assert text(pair) == 'pair()' and pair['data']['rhs_index'] == 0
        calls = [r for r in occs if r['data']['kind'] == 'CALL']
        assert len(calls) == 1 and calls[0]['data']['owner']['id'] == pair['id']
    elif name == 'standard':
        assert bundle['analysis']['semantic_status'] == 'COMPLETE'
        call = next(r['data'] for r in occs if r['data']['kind'] == 'CALL')
        target = call['binding']['target']
        assert target['scope'] == 'EXTERNAL' and target['module_path'] == 'std'
        assert target['package_path'] == 'strings' and target['name'] == 'TrimSpace'
        assert target['locator'] == {'status': 'EXACT', 'form': 'PACKAGE_OBJECT', 'name': 'TrimSpace'}
        qualifiers = [r['data']['binding'] for r in occs if r['data']['kind'] == 'IDENTIFIER' and r['data']['source_text'] == 'text']
        assert qualifiers and all(q['package_path'] == 'strings' and q['name'] == 'strings' and q['locator']['form'] == 'PACKAGE' for q in qualifiers)
    elif name == 'boundary':
        assert bundle['analysis']['semantic_status'] == 'COMPLETE'
        calls = {text(r): r['data'] for r in occs if r['data']['kind'] == 'CALL'}
        accesses = {text(r): r['data'] for r in occs if r['data']['kind'] == 'ACCESS'}
        for site, owner in [('a.Save()', 'A'), ('b.Save()', 'B'), ('w.Save()', 'A')]:
            target = calls[site]['binding']['target']
            assert target['scope'] == 'EXTERNAL' and target['package_path'] == 'example.invalid/dep/store'
            assert target['locator'] == {'status': 'EXACT', 'form': 'NAMED_MEMBER', 'owner': owner, 'member_kind': 'METHOD', 'member': 'Save'}
        for site, owner in [('a.ID', 'A'), ('b.ID', 'B')]:
            assert accesses[site]['target']['locator']['owner'] == owner
        assert calls['w.Save()']['selection']['declared_receiver_form'] == 'POINTER'
        assert not any(d['data'].get('name') in {'A', 'B', 'Save', 'ID'} for d in decls), 'dependency bodies must not be emitted'
    elif name == 'ownership':
        assert bundle['analysis']['semantic_status'] == 'COMPLETE'
        inner, value = named('Inner'), named('Value')
        assert data(inner['owner'])['name'] == 'Outer'
        anon = data(value['owner'])
        assert anon['kind'] == 'ANONYMOUS_TYPE'
        assert data(anon['owner'])['name'] == 'Inner'
        assert len([d for d in decls if d['data']['kind'] == 'ANONYMOUS_TYPE']) == 1
    elif name == 'parse':
        assert bundle['analysis']['semantic_status'] == 'PARTIAL'
        named('Survives')
        f = next(r['data'] for r in rows if r['family'] == 'file' and r['data']['path'] == 'main.go')
        assert f['membership'] == 'ACTIVE' and f['semantic_inclusion'] == 'SELECTED'
        assert f['parse_status'] == 'ERROR' and f['content_base64'] and f['diagnostic_refs']
        assert f['inventory']['status'] in {'PARTIAL', 'UNOBSERVABLE'}
    elif name == 'extended':
        calls = {text(r): r['data'] for r in occs if r['data']['kind'] == 'CALL'}
        assert calls['e.Error()']['binding']['target']['scope'] == 'PREDECLARED'
        assert calls['e.Error()']['dispatch'] == {'kind': 'INTERFACE', 'status': 'UNKNOWN'}
        promoted = calls['wrap.Run()']; target = data(promoted['binding']['target'])
        assert data(target['owner'])['name'] == 'Worker'
        assert promoted['selection']['declared_receiver_form'] == 'POINTER'
        assert data(calls['helper.Ping()']['binding']['target'])['name'] == 'Ping'
        assert calls['f()']['binding']['status'] == 'DYNAMIC'
        assert any(r['data']['kind'] == 'CLOSURE' for r in decls)
        assert any(r['data']['kind'] == 'ACCESS' for r in occs)
        # Valid source uses supported embeddings/generics/closures; ordinary
        # unknown interface/function-value dispatch is not required static loss.
        assert bundle['analysis']['semantic_status'] == 'COMPLETE'
    else:
        raise ValueError(name)

def check_oracle_mutations(bundle):
    def reject(mutant, label):
        try: assert_fixture('positive', mutant)
        except AssertionError: print('PASS oracle rejects', label)
        else: raise AssertionError('oracle missed ' + label)
    mutant = copy.deepcopy(bundle)
    run = next(r for r in mutant['records'] if r['family'] == 'declaration' and r['data'].get('name') == 'Run')
    first = min((r for r in mutant['records'] if r['family'] == 'occurrence' and r['data']['kind'] == 'CALL'), key=lambda r: r['data']['span']['start'])
    first['data']['binding']['target']['id'] = run['id']
    reject(mutant, 'wrong existing target')
    mutant = copy.deepcopy(bundle)
    second = next(r for r in mutant['records'] if r['family'] == 'occurrence' and r['data']['kind'] == 'CALL' and r['data']['span']['start'] == 45)
    mutant['records'].remove(second)
    for r in mutant['records']:
        if r['family'] == 'file' and r['data']['path'] == 'use.go':
            for row in r['data']['inventory']['categories']:
                if row['category'] == 'CALL_EXPR': row['observed'] -= 1; row['emitted'] -= 1
    reject(mutant, 'joint source-site/counter omission')

if __name__ == '__main__':
    name, directory = sys.argv[1:]
    bundle = json.loads((Path(directory)/'native.json').read_bytes())
    assert_fixture(name, bundle)
    print('PASS source oracle:', name)
    if name == 'positive': check_oracle_mutations(bundle)
