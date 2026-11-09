"""Source-derived assertions for the compact generic/receiver witness."""
import base64

def check(bundle):
    assert bundle['analysis']['semantic_status'] == 'COMPLETE'
    records = bundle['records']
    by_id = {r['id']: r for r in records}
    def data(ref): return by_id[ref['id']]['data']
    def text(d):
        sp = d['span']
        return base64.b64decode(data(d['file'])['content_base64'])[sp['start']:sp['end']].decode()
    declarations = [r['data'] for r in records if r['family'] == 'declaration']
    occurrences = [r['data'] for r in records if r['family'] == 'occurrence']
    calls = {text(d): d for d in occurrences if d['kind'] == 'CALL'}
    call = calls['new(1)']
    assert call['binding']['status'] == 'BOUND' and data(call['binding']['target'])['name'] == 'new'
    assert calls['Pair[int, string](1, "x")']['type_argument_texts'] == ['int', 'string']
    assert calls['Pair("x", 1)']['type_argument_texts'] == ['string', 'int']
    for spelling in ['Pair[int, string](1, "x")', 'Pair("x", 1)']:
        call = calls[spelling]
        assert len(call['type_argument_refs']) == 2
        assert data(call['binding']['target'])['name'] == 'Pair'
    method = data(calls['b.Get()']['binding']['target'])
    assert method['kind'] == 'METHOD' and data(method['owner'])['name'] == 'Box'
    assert data(method['receiver']['parameter'])['name'] == '_m'
    assert len(method['type_parameters']) == 1
    receiver_t = method['type_parameters'][0]
    box = data(method['owner'])
    assert receiver_t != box['type_parameters'][0], 'receiver T is a separate declaration'
    uses = [d for d in occurrences if d['kind'] == 'TYPE_USE']
    assert any(d.get('instance_state') == 'OPEN' and d['type_argument_texts'] == ['T'] for d in uses)
    assert any(d.get('instance_state') == 'CONCRETE' and d['type_argument_texts'] == ['int'] for d in uses)
    assert any(d['role'] == 'CONSTRAINT' and d['type_text'] == 'Key' for d in uses)
    relations = [r['data'] for r in records if r['family'] == 'relation'
                 and data(r['data']['source']).get('name') == 'Box'
                 and data(r['data']['target']).get('name') == 'Reader']
    assert {d['form'] for d in relations} == {'VALUE', 'POINTER'}
    for relation in relations:
        for field in ['source_instance_witness', 'target_instance_witness']:
            witness = data(relation[field]['occurrence'])
            assert witness['instance_state'] == 'CONCRETE' and witness['type_argument_texts'] == ['int']
    interface_call = calls['r.Read()']
    assert interface_call['dispatch'] == {'kind': 'INTERFACE', 'status': 'UNKNOWN'}
    conversions = [d for d in occurrences if d['kind'] == 'CONVERSION']
    assert len(conversions) == 3
    assert all(data(d['target'])['kind'] == 'ANONYMOUS_TYPE' for d in conversions)
    generated = next(r['data'] for r in records if r['family'] == 'file' and r['data']['path'] == 'generated.go')
    assert generated['origin'] == 'GENERATED' and generated['semantic_inclusion'] == 'SELECTED'
    assert any(d.get('name') == '_m' and d['kind'] == 'PARAMETER' and d['origin'] == 'GENERATED' for d in declarations)
    assert not any(r['family'] == 'diagnostic' for r in records)
    switch_vars = [d for d in declarations if d.get('name') == 'v' and d['kind'] == 'LOCAL_BINDING' and data(d['owner']).get('name') == 'Switch']
    assert len(switch_vars) == 3
    assert {d['inferred_type_text'] for d in switch_vars} == {'int', 'string', 'any'}
    switch_uses = [d for d in occurrences if d['kind'] == 'IDENTIFIER' and d['source_text'] == 'v' and d.get('binding') and data(d['owner']).get('name') == 'Switch']
    assert len({d['binding']['id'] for d in switch_uses}) == 3
    assert any(d['kind'] == 'IDENTIFIER' and d['source_text'] == 'v' and d['role'] == 'DECLARATION' and 'binding' not in d and data(d['owner']).get('name') == 'Switch' for d in occurrences)
    for owner, spelling in [('Embedded', 'Box[int]'), ('EmbeddedPointer', '*Box[int]')]:
        field = next(d for d in declarations if d['kind'] == 'FIELD' and data(d['owner']).get('name') == owner)
        assert text(field) == spelling and field['name'] == 'Box' and field['type_status'] == 'KNOWN'
    promoted = calls['e.Get()']
    assert data(data(promoted['binding']['target'])['owner'])['name'] == 'Box'
    assert promoted['selection']['promotion_path'] == [0, 0]
