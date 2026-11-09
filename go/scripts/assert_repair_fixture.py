"""Narrow source oracles, independent of native inventories and type-use emission."""
import base64
import copy


def check(name, bundle):
    rows = bundle['records']
    index = {r['id']: r for r in rows}
    def data(ref): return index[ref['id']]['data']
    def path(d): return data(d['file'])['path']
    def source(d): return base64.b64decode(data(d['file'])['content_base64'])
    def text(d): return source(d)[d['span']['start']:d['span']['end']].decode()
    decls = [r['data'] for r in rows if r['family'] == 'declaration']
    occs = [r['data'] for r in rows if r['family'] == 'occurrence']
    diagnostics = [r for r in rows if r['family'] == 'diagnostic']
    if name not in {'repair-unresolvable-receiver', 'repair-multi-type-error'}:
        assert bundle['analysis']['semantic_status'] == 'COMPLETE', diagnostics
    if name == 'repair-semantic':
        inferred = [d for d in occs if d['kind'] == 'TYPE_USE' and path(d) == 'inferred/inferred.go'
                    and d['type_origin'] == 'INFERRED' and d.get('instance_state') == 'CONCRETE'
                    and data(d['target']).get('name') == 'Box']
        assert {text(d) for d in inferred} >= {'Value', 'Make(1)'}, 'CODEX-001 inferred-only source obligation'
        assert all(d['type_argument_texts'] == ['int'] for d in inferred)
        assert b'Box[int]' not in source(inferred[0]), 'inferred-only control must have no written concrete Box'
        for package in ['inferred', 'explicit']:
            relations = [r['data'] for r in rows if r['family'] == 'relation'
                         and data(r['data']['source']).get('name') == 'Box'
                         and path(data(r['data']['source'])) == package+'/'+package+'.go']
            assert {d['form'] for d in relations} == {'VALUE', 'POINTER'}, ('CODEX-001 relations', package)
            for d in relations:
                witness = data(d['source_instance_witness']['occurrence'])
                assert witness['kind'] == 'TYPE_USE' and witness['instance_state'] == 'CONCRETE'
        access = sorted((d for d in occs if d['kind'] == 'ACCESS' and path(d) == 'access/access.go'), key=lambda d: d['span']['start'])
        expected = [('G','WRITE'),('G','WRITE'),('G','READ_WRITE'),('G','READ_WRITE'),('G','ADDRESS'),('G','ADDRESS'),
                    ('s.F','WRITE'),('s.F','WRITE'),('s.F','READ_WRITE'),('s.F','READ_WRITE'),('s.F','ADDRESS'),('s.F','ADDRESS'),('G','WRITE'),
                    ('G','READ'),('s.F','READ'),('Ptr','READ'),('s.F','WRITE'),('s.F','WRITE'),('G','READ_WRITE')]
        assert [(text(d),d['access']) for d in access] == expected, 'CODEX-002 source lvalue/indirection controls'
        comment = next(d for d in occs if d['kind'] == 'COMMENT' and path(d) == 'crlf/crlf.go')
        assert text(comment) == '/* Doc\r\nsecond\r\n*/' and comment['source_text'] == text(comment), 'CODEX-003 physical CRLF token'
        assert comment['attachment'] == 'DOC' and data(comment['target'])['name'] == 'Record'
        tag = next(d for d in occs if d['kind'] == 'TAG' and path(d) == 'crlf/crlf.go')
        assert tag['source_text'] == '`json:"value"\r\nxml:"value"`', 'passing raw-tag CRLF control'
        uses = [d for d in occs if d['kind'] == 'TYPE_USE' and path(d) == 'controls/controls.go']
        assert any(text(d) == 'Plain' and d['role'] == 'RECEIVER' for d in uses), 'CLAUDE-003 receiver'
        for role in ['PARAMETER','RESULT','CONSTRAINT','EMBED','INSTANTIATION']:
            assert any(d['role'] == role for d in uses), ('CLAUDE-003 role', role)
        assert all(d['role'] == 'INSTANTIATION' for d in uses if text(d) == 'Box[[]int]')
        for n in ['X','Y']:
            d = next(d for d in decls if d.get('name') == n)
            assert text(d) == n and [text(data(r)) for r in d['type_use_refs']] == ['Plain'], 'CLAUDE-001 shared written type outside name span'
        pair = next(d for d in occs if d['kind'] == 'TYPE_USE' and text(d) == 'Pair(1)')
        assert pair['type_origin'] == 'INFERRED' and pair['type_argument_texts'] == ['int'], 'tuple result witness'
        assert any(d.get('instance_state') == 'OPEN' for d in uses), 'OPEN control'
        assert any(data(d['target']).get('kind') == 'ALIAS' for d in uses if d['target']['scope'] == 'LOCAL'), 'alias control'
        comments = [d for d in occs if d['kind'] == 'COMMENT' and path(d) == 'controls/controls.go']
        assert any(d['attachment'] == 'FILE' for d in comments)
        assert any(d['attachment'] == 'TRAILING' and data(d['target']).get('name') == 'F' for d in comments)
        assert any(d['attachment'] == 'UNATTACHED' for d in comments)
    elif name == 'repair-declared-type-use':
        for n,count in [('Registry',2),('local',1)]:
            d = next(d for d in decls if d.get('name') == n)
            assert text(d) == n and len(d['type_use_refs']) == count, 'CLAUDE-001 true type syntax association'
            assert [text(data(r)) for r in d['type_use_refs']] == ['Unit']*count
    elif name == 'repair-doc-comment':
        cs = [d for d in occs if d['kind'] == 'COMMENT']
        assert [(d['attachment'], data(d['target']).get('name')) for d in sorted(cs,key=lambda d:d['span']['start'])] == [('DOC','Run'),('TRAILING','Run')], 'CLAUDE-002 actual attachment'
    elif name == 'repair-blank-short-var':
        blanks = [d for d in decls if d.get('name') == '_']
        assert len(blanks) == 2 and all(d['kind'] == 'BLANK_BINDING' for d in blanks), 'CLAUDE-011 := and range, assignment excluded'
        assert not any(d['kind'] == 'IDENTIFIER' and d['source_text'] == '_' for d in occs)
    elif name == 'repair-unresolvable-receiver':
        assert bundle['analysis']['semantic_status'] == 'PARTIAL'
        assert not any(d['kind'] == 'METHOD' for d in decls), 'CLAUDE-007 no fabricated receiver owner'
        assert any(d.get('name') == 'Survives' for d in decls)
        assert any(r['data']['code'] == 'UNSUPPORTED_NATIVE_FACT' for r in diagnostics)
        assert any(r['data']['inventory']['status'] == 'PARTIAL' for r in rows if r['family'] == 'file' and r['data']['path'] == 'main.go')
    elif name == 'repair-multi-type-error':
        errors = [r for r in diagnostics if r['data']['code'] == 'TYPE_ERROR']
        assert len(errors) == 2, 'CLAUDE-006 distinct source errors'
        raw = next(base64.b64decode(r['data']['content_base64']) for r in rows if r['family'] == 'file' and r['data']['path'] == 'main.go')
        assert {r['data']['span']['start'] for r in errors} == {raw.index(b'MissingOne'),raw.index(b'MissingTwo')}
        assert all(r['key']['ingredients']['ordinal'] == 0 for r in errors)
    elif name in {'repair-conversion','repair-conversion-control'}:
        conversions = [d for d in occs if d['kind'] == 'CONVERSION']
        assert any(data(d['target'])['kind'] == 'DEFINED_TYPE' for d in conversions)
        if name == 'repair-conversion':
            assert any(text(d) == 'T(x)' and data(d['target'])['kind'] == 'TYPE_PARAMETER' for d in conversions), 'CODEX-006 conversion-only gate'
        assert not any(d['kind'] == 'CALL' for d in occs), 'conversions excluded from calls'
    else:
        raise ValueError(name)


def omission_control(bundle):
    mutant = copy.deepcopy(bundle)
    removed = [r for r in mutant['records'] if r['family'] == 'occurrence' and r['data']['kind'] == 'TYPE_USE'
               and r['data']['type_origin'] == 'INFERRED']
    for r in removed:
        mutant['records'].remove(r)
        f = next(f for f in mutant['records'] if f['id'] == r['data']['file']['id'])
        row = next(c for c in f['data']['inventory']['categories'] if c['category'] == 'TYPE_USE')
        row['observed'] -= 1; row['emitted'] -= 1
    try:
        check('repair-semantic',mutant)
    except AssertionError as e:
        assert 'CODEX-001' in str(e)
        return
    raise AssertionError('CLAUDE-004 source oracle accepted joint omission')
