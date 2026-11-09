"""Native-only diagnostic/source controls on explicit, already-produced bundles."""
import copy
import json
from pathlib import Path
import subprocess
import sys
from verified_java import verified_build
from check_repair_validator import reidentify, raw
from assert_fixture import assert_fixture

def read(p): return json.loads(p.read_bytes())

def main():
    positive, parse, receiver, output = map(Path, sys.argv[1:])
    output.mkdir(parents=True)
    build = verified_build()
    result = {'fixtures': [], 'validator': [], 'java_build': build}
    for name, native in [('positive', positive), ('parse', parse), ('repair-unresolvable-receiver', receiver)]:
        n = read(native/'native.json')
        assert_fixture(name, n)
        for r in n['records']:
            links = r['data'].get('diagnostic_refs', [])
            assert len(links) == len({v['id'] for v in links}), r['id']
        if name != 'positive':
            assert n['analysis']['semantic_status'] == 'PARTIAL'
            f = next(r for r in n['records'] if r['family']=='file' and r['data']['path']=='main.go')
            assert f['data']['content_base64'] and f['data']['inventory']['status']=='PARTIAL'
            assert any(r['data'].get('name')=='Survives' for r in n['records'])
        result['fixtures'].append({'fixture':name,'native':str(native),'semantic_status':n['analysis']['semantic_status']})
    base = receiver
    java = ['java', '-cp', build['classpath'], 'org.mono2micro.goparser.Main']
    for name in ['unique-partial', 'duplicate-id', 'distinct-same-anchor']:
        n = read(base/'native.json')
        f = next(r for r in n['records'] if r['family']=='file' and r['data']['path']=='main.go')
        if name=='duplicate-id':
            f['data']['diagnostic_refs'].append(copy.deepcopy(f['data']['diagnostic_refs'][0]))
        elif name=='distinct-same-anchor':
            d = copy.deepcopy(next(r for r in n['records'] if r['family']=='diagnostic' and r['data']['code']=='UNSUPPORTED_NATIVE_FACT'))
            d['key']['ingredients']['ordinal'] += 1
            n['records'].append(d); reidentify(d,n)
            f['data']['diagnostic_refs'].append({'scope':'LOCAL','id':d['id']})
        folder = output/'validator'/name; folder.mkdir(parents=True)
        (folder/'native.json').write_bytes(raw(n))
        command = java+['validate-file',str(base/'input.json'),str(folder/'native.json'),str(folder/'validation.json')]
        run = subprocess.run(command,capture_output=True,text=True)
        validation = read(folder/'validation.json')
        expected = 'DUPLICATE' if name=='duplicate-id' else 'VALID'
        actual = validation['errors'][0]['code'] if validation['errors'] else 'VALID'
        assert actual==expected and run.returncode==(1 if name=='duplicate-id' else 0),validation
        result['validator'].append({'case':name,'command':command,'exit_status':run.returncode,'validation':validation})

    result['status']='PASS'
    (output/'checks.json').write_text(json.dumps(result,indent=2)+'\n')
    print('PASS native diagnostic links, source recovery and COMPLETE control:', output)

if __name__=='__main__': main()
