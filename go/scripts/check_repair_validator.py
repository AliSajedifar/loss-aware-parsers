"""Small named counterexamples, with refreshed byte bindings, not an audit."""
import copy
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
import sys
from verified_java import verified_build, ROOT


def raw(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True, separators=(',', ':')).encode()


def sha(data): return hashlib.sha256(data).hexdigest()


def closeout_checks(control_input, control_native, facts, controls, output):
    """Three audited deltas plus focused neighbours, using retained real facts."""
    output.mkdir(parents=True)
    build=verified_build(); java=['java','-cp',build['classpath'],'org.mono2micro.goparser.Main']
    original=json.loads(control_native.read_bytes()); results=[]
    def check(name,n,inp,expected='VALID',detail=''):
        folder=output/name; folder.mkdir()
        (folder/'native.json').write_bytes(raw(n)); (folder/'input.json').write_bytes(inp.read_bytes())
        command=java+['validate-file',str(folder/'input.json'),str(folder/'native.json'),str(folder/'validation.json')]
        run=subprocess.run(command,capture_output=True,text=True)
        validation=json.loads((folder/'validation.json').read_bytes())
        actual=validation['errors'][0]['code'] if validation['errors'] else 'VALID'
        assert actual==expected and run.returncode==(0 if expected=='VALID' else 1),(name,validation,run.stderr)
        assert not detail or detail in validation['errors'][0]['detail'],(name,validation)
        results.append(dict(case=name,command=command,exit_status=run.returncode,expected=expected,validation=validation))
        print('PASS closeout',name,flush=True)
    def local_and_call(rows):
        local=next(r for r in rows if r['family']=='declaration' and r['data'].get('name')=='Local')
        ref={'scope':'LOCAL',**({'id':local['id']} if 'id' in local else {'key':local['key']})}
        call=next(r for r in rows if r['data'].get('kind')=='CALL' and r['data']['binding']['target']==ref)
        return local,call
    mutations={
        'unknown-declaration-origin':('SHAPE','unknown discriminator ALIEN'),
        'scalar-tag-refs':('SHAPE','tag_refs array'),
        'nongeneric-type-arguments':('SEMANTIC_STATE','nongeneric form'),
    }
    def mutate(rows,name):
        local,call=local_and_call(rows)
        if name=='unknown-declaration-origin': local['data']['origin']='ALIEN'
        elif name=='scalar-tag-refs': local['data']['tag_refs']=42
        else: call['data'].update(type_argument_texts=['invented'],type_argument_refs=[[]])
    check('supplied-control',original,control_input)
    for name,(expected,detail) in mutations.items():
        n=copy.deepcopy(original); mutate(n['records'],name);check(name,n,control_input,expected,detail)
        folder=output/('facts-'+name);folder.mkdir()
        rows=[json.loads(line) for line in (facts/'facts.ndjson').read_bytes().splitlines()]
        mutate(rows,name);content=b''.join(raw(r)+b'\n' for r in rows)
        (folder/'facts.ndjson').write_bytes(content);(folder/'input.json').write_bytes((facts/'input.json').read_bytes())
        from collections import Counter
        completion=json.loads((facts/'complete.json').read_bytes())
        counts=Counter(r['family'] for r in rows)
        completion.update(facts_bytes=len(content),facts_sha256=sha(content),input_sha256=sha((folder/'input.json').read_bytes()),record_counts={k:counts[k] for k in completion['record_counts']})
        (folder/'complete.json').write_bytes(raw(completion))
        dest=output/('producer-'+name); command=java+['assemble',str(folder),str(dest),build['source_sha256']]
        run=subprocess.run(command,capture_output=True,text=True)
        assert run.returncode==1 and detail in run.stderr and 'native validation failed' in run.stderr and not (dest/'complete.json').exists(),(name,run.stderr)
        results.append(dict(case='producer-'+name,command=command,exit_status=run.returncode,transport=completion,
                            validation=json.loads((dest/'validation.json').read_bytes()),published_completion=False,stderr=run.stderr))
    for value in ['AUTHORED','GENERATED','UNKNOWN']:
        n=copy.deepcopy(original);local,_=local_and_call(n['records']);local['data']['origin']=value
        check('origin-domain-'+value,n,control_input)
    for name,value in [('empty',[]),('scalar-member',[42]),('malformed-member',[{}]),('wrong-family',None)]:
        n=copy.deepcopy(original);local,_=local_and_call(n['records'])
        local['data']['tag_refs']=value if value is not None else [{'scope':'LOCAL','id':local['id']}]
        check('tags-'+name,n,control_input,'VALID' if name=='empty' else 'REFERENCE' if name=='wrong-family' else 'SHAPE')
    for name,base in controls.items():
        n=json.loads((base/'native.json').read_bytes());check('retained-'+name,n,base/'input.json')
    # A real TAG occurrence proves the optional backlink's positive and wrong-target cases.
    base=controls['extended'];n=json.loads((base/'native.json').read_bytes());idx={r['id']:r for r in n['records']}
    tag=next(r for r in n['records'] if r['data'].get('kind')=='TAG');field=idx[tag['data']['target']['id']]
    field['data']['tag_refs']=[{'scope':'LOCAL','id':tag['id']}]
    check('tag-backlink-control',n,base/'input.json')
    bad=copy.deepcopy(n);other=next(r for r in bad['records'] if r['data'].get('kind')=='FIELD' and r['id']!=field['id'])
    next(r for r in bad['records'] if r['id']==field['id'])['data'].pop('tag_refs')
    other['data']['tag_refs']=[{'scope':'LOCAL','id':tag['id']}]
    check('tag-wrong-target',bad,base/'input.json','REFERENCE','tag_refs target backlink')
    bad=copy.deepcopy(n); f=next(r for r in bad['records'] if r['id']==field['id'])
    wrong=next(r for r in bad['records'] if r['family']=='occurrence' and r['data']['kind']!='TAG')
    f['data']['tag_refs']=[{'scope':'LOCAL','id':wrong['id']}]
    check('tag-wrong-kind',bad,base/'input.json','REFERENCE','tag_refs TAG kind')
    base=controls['semantic']; n=json.loads((base/'native.json').read_bytes());idx={r['id']:r for r in n['records']}
    for name in ['empty-inner','arity','missing-pair','nongeneric-type-use']:
        bad=copy.deepcopy(n); rows=bad['records']
        call=next(r['data'] for r in rows if r['data'].get('kind')=='CALL' and r['data'].get('type_argument_texts'))
        expected='SEMANTIC_STATE';detail=''
        if name=='empty-inner': call['type_argument_refs']=[[] for _ in call['type_argument_texts']];expected='VALID'
        elif name=='arity': call['type_argument_texts'].append('invented');call['type_argument_refs'].append([]);detail='established generic arity'
        elif name=='missing-pair': call.pop('type_argument_refs');detail='paired type arguments'
        elif name=='nongeneric-type-use':
            target=next(r['data'] for r in rows if r['data'].get('kind')=='TYPE_USE' and r['data']['target']['scope']=='LOCAL' and idx[r['data']['target']['id']]['data'].get('kind')=='TYPE_PARAMETER')
            target.update(type_argument_texts=['invented'],type_argument_refs=[[]],instance_state='CONCRETE');detail='nongeneric form'
        check(name,bad,base/'input.json',expected,detail)
    base=controls['homebox-losses'];n=json.loads((base/'native.json').read_bytes());idx={r['id']:r for r in n['records']}
    call=next(r['data'] for r in n['records'] if r['data'].get('kind')=='CALL' and r['data']['binding']['target'].get('id') in idx and idx[r['data']['binding']['target']['id']]['data'].get('name')=='new')
    call.update(type_argument_texts=['invented'],type_argument_refs=[[]])
    check('nongeneric-call-returning-generic-type',n,base/'input.json','SEMANTIC_STATE','nongeneric form')
    (output/'checks.json').write_text(json.dumps({'build':build,'cases':results},indent=2)+'\n')
    return results


def reidentify(row, bundle):
    ingredients = row['key']['ingredients']
    parts = [('kind',row['key']['kind'])]+[(k,v['id'] if isinstance(v,dict) else str(v)) for k,v in sorted(ingredients.items())]
    row['semantic_key'] = 'go-id-v1|'+'|'.join(k+'='+str(len(v.encode()))+':'+v for k,v in parts)
    row['id'] = row['key']['kind']+':'+sha(('identity-scheme=go-id-v1\n'+row['semantic_key']).encode())
    bundle['records'].sort(key=lambda r:(r['family'],r['semantic_key'].encode()))


def main():
    parser=argparse.ArgumentParser()
    parser.add_argument('semantic',type=Path)
    parser.add_argument('partial',type=Path)
    parser.add_argument('output',type=Path)
    parser.add_argument('--facts',type=Path,help='Retained semantic facts when native output is in a separate scratch directory')
    args=parser.parse_args()
    semantic, partial, output = args.semantic, args.partial, args.output
    output.mkdir(parents=True)
    build=verified_build();java=['java','-cp',build['classpath'],'org.mono2micro.goparser.Main']
    original=json.loads((semantic/'native.json').read_bytes())
    results=[]
    cases=['control','partial-package','unavailable-package','unknown-nested-ref','scalar-nested-ref',
           'wrong-witness-key','wrong-witness-endpoint','non-type-witness','open-witness','nongeneric-witness',
           'alias-witness-control','dangling-ref-control','unknown-field-control','partial-control']
    for name in cases:
        base=partial if name=='partial-control' else semantic
        n=json.loads((base/'native.json').read_bytes())
        rows=n['records'];index={r['id']:r for r in rows}
        relation=next((r for r in rows if r['family']=='relation' and
                       index[index[r['data']['source']['id']]['data']['file']['id']]['data']['path']=='controls/controls.go' and
                       index[r['data']['source']['id']]['data'].get('name')=='Box'),None)
        expected='VALID';detail=''
        if name in {'partial-package','unavailable-package'}:
            next(r for r in rows if r['family']=='package')['data']['status']='PARTIAL' if name=='partial-package' else 'UNAVAILABLE'
            expected='SEMANTIC_STATE';detail='unavailable evidence requires diagnostic'
        elif name in {'unknown-nested-ref','scalar-nested-ref','dangling-ref-control'}:
            call=next(r for r in rows if r['data'].get('kind')=='CALL' and r['data'].get('type_argument_refs'))
            call['data']['type_argument_refs'][0]=[{'unexpected':True}] if name=='unknown-nested-ref' else [42] if name=='scalar-nested-ref' else [{'scope':'LOCAL','id':'go-decl:'+'0'*64}]
            expected='REFERENCE' if name=='dangling-ref-control' else 'SHAPE'
        elif name=='unknown-field-control':
            n['analysis']['unexpected']=True;expected='SHAPE'
        elif name.endswith('witness') or name.startswith('wrong-witness') or name=='alias-witness-control':
            d=relation['data'];ki=relation['key']['ingredients']
            if name in {'wrong-witness-key','wrong-witness-endpoint'}:
                witness=copy.deepcopy(d['target_instance_witness'])
                expected='IDENTITY' if name=='wrong-witness-key' else 'REFERENCE'
                detail='instance witness key/data' if name=='wrong-witness-key' else 'instance witness endpoint'
            elif name=='non-type-witness':
                r=next(r for r in rows if r['data'].get('kind')=='IDENTIFIER')
                witness={'kind':'OBSERVED_INSTANCE','occurrence':{'scope':'LOCAL','id':r['id']}}
                expected='SEMANTIC_STATE';detail='concrete TYPE_USE witness required'
            elif name=='open-witness':
                r=next(r for r in rows if r['data'].get('instance_state')=='OPEN')
                witness={'kind':'OBSERVED_INSTANCE','occurrence':{'scope':'LOCAL','id':r['id']}}
                expected='SEMANTIC_STATE';detail='concrete TYPE_USE witness required'
            elif name=='nongeneric-witness':
                witness={'kind':'NONGENERIC'};ki['source_instance']='UNINSTANTIATED_NOT_GENERIC'
                expected='SEMANTIC_STATE';detail='generic endpoint needs observed instance'
            else:
                r=next(r for r in rows if r['data'].get('kind')=='TYPE_USE' and r['data'].get('instance_state')=='CONCRETE'
                       and r['data']['target']['scope']=='LOCAL' and index[r['data']['target']['id']]['data']['kind']=='ALIAS')
                witness={'kind':'OBSERVED_INSTANCE','occurrence':{'scope':'LOCAL','id':r['id']}}
            d['source_instance_witness']=witness
            if name!='wrong-witness-key':
                if witness['kind']=='OBSERVED_INSTANCE': ki['source_instance']={'id':witness['occurrence']['id']}
                reidentify(relation,n)
        folder=output/name;folder.mkdir()
        (folder/'input.json').write_bytes((base/'input.json').read_bytes())
        (folder/'native.json').write_bytes(raw(n))
        command=java+['validate-file',str(folder/'input.json'),str(folder/'native.json'),str(folder/'validation.json')]
        run=subprocess.run(command,capture_output=True,text=True)
        validation=json.loads((folder/'validation.json').read_bytes())
        actual=validation['errors'][0]['code'] if validation['errors'] else 'VALID'
        assert actual==expected and run.returncode==(0 if expected=='VALID' else 1),(name,validation)
        assert not detail or detail in validation['errors'][0]['detail'],(name,validation)
        results.append({'group':'direct','case':name,'command':command,'exit_status':run.returncode,
                        'expected':expected,'validation':validation})
        print('PASS',name,expected,flush=True)
    # Five envelope witnesses replace the former 14-case bundle sweep. Invalid
    # semantics must be rechecked even when every hash and saved VALID is forged.
    for name in ['complete-control','partial-control','forged-valid-nested-ref','hash-length-mismatch','bound-receipt-mismatch']:
        base=partial if name=='partial-control' else semantic
        folder=output/('envelope-'+name);folder.mkdir()
        for filename in ['input.json','native.json','validation.json','complete.json']:
            (folder/filename).write_bytes((base/filename).read_bytes())
        completion=json.loads((folder/'complete.json').read_bytes())
        expected_detail=''
        if name=='forged-valid-nested-ref':
            (folder/'native.json').write_bytes((output/'unknown-nested-ref/native.json').read_bytes())
            validation={'version':'go-native-validation-v1','native_sha256':sha((folder/'native.json').read_bytes()),'status':'VALID','errors':[]}
            (folder/'validation.json').write_bytes(raw(validation))
            completion.update(native_sha256=validation['native_sha256'],native_bytes=(folder/'native.json').stat().st_size,
                              validation_sha256=sha((folder/'validation.json').read_bytes()))
            expected_detail='SHAPE'
        elif name=='hash-length-mismatch':
            completion.update(native_sha256='0'*64,native_bytes=completion['native_bytes']+1)
            expected_detail='INCOMPLETE: native bundle hashes'
        elif name=='bound-receipt-mismatch':
            validation=json.loads((folder/'validation.json').read_bytes());validation['native_sha256']='0'*64
            (folder/'validation.json').write_bytes(raw(validation))
            completion['validation_sha256']=sha((folder/'validation.json').read_bytes())
            expected_detail='INCOMPLETE: validation receipt'
        (folder/'complete.json').write_bytes(raw(completion))
        command=java+['validate',str(folder)]
        run=subprocess.run(command,capture_output=True,text=True)
        assert run.returncode==(1 if expected_detail else 0),(name,run.stderr)
        assert not expected_detail or expected_detail in run.stderr,(name,run.stderr)
        results.append({'group':'envelope','case':name,'command':command,'exit_status':run.returncode,'expected_detail':expected_detail,'stderr':run.stderr})
        print('PASS envelope',name,flush=True)
    # Exercise the producer gate too: original saved facts with only the precise
    # malformed field changed, transport hashes refreshed, no successful native completion.
    facts=args.facts or semantic.parent/'facts'
    for name in ['partial-package','unknown-nested-ref']:
        folder=output/('facts-'+name);folder.mkdir()
        records=[json.loads(line) for line in (facts/'facts.ndjson').read_bytes().splitlines()]
        if name=='partial-package': next(r for r in records if r['family']=='package')['data']['status']='PARTIAL'
        else: next(r for r in records if r['data'].get('kind')=='CALL' and r['data'].get('type_argument_refs'))['data']['type_argument_refs'][0]=[{'unexpected':True}]
        content=b''.join(raw(r)+b'\n' for r in records)
        (folder/'facts.ndjson').write_bytes(content);(folder/'input.json').write_bytes((facts/'input.json').read_bytes())
        c=json.loads((facts/'complete.json').read_bytes());c.update(facts_sha256=sha(content),facts_bytes=len(content))
        (folder/'complete.json').write_bytes(raw(c))
        command=java+['assemble',str(folder),str(output/('producer-'+name)),build['source_sha256']]
        run=subprocess.run(command,capture_output=True,text=True)
        assert run.returncode==1 and 'native validation failed' in run.stderr and not (output/('producer-'+name)/'complete.json').exists(),run.stderr
        results.append({'group':'producer','case':'producer-'+name,'command':command,'exit_status':run.returncode,'stderr':run.stderr,'published_completion':False})
    (output/'checks.json').write_text(json.dumps({'build':build,'cases':results},indent=2)+'\n')
    print('PASS producer and bundle validator boundaries:', output)


if __name__=='__main__': main()
