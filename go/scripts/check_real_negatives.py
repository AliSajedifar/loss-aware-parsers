"""A few categorized structural failures applied to retained real fixture output."""
import copy
import json
from verified_java import verified_build
import os
from pathlib import Path
import subprocess
import sys
import time
import uuid

ROOT = Path(__file__).resolve().parents[1]
positive, partial = map(Path, sys.argv[1:])
output = ROOT/'runs/v2'/('real-negatives-'+uuid.uuid4().hex)
output.mkdir(parents=True)
cp = verified_build(ROOT)['classpath']
base = json.loads((positive/'native.json').read_bytes())
results = []

def check(name, native, input_dir, expected):
    path, report = output/(name+'.json'), output/(name+'-validation.json')
    path.write_bytes(native if isinstance(native, bytes) else json.dumps(native).encode())
    command = ['java', '-cp', cp, 'org.mono2micro.goparser.Main', 'validate-file',
               str(input_dir/'input.json'), str(path), str(report)]
    start = time.perf_counter()
    run = subprocess.run(command, cwd=ROOT, capture_output=True)
    receipt = json.loads(report.read_bytes())
    actual = receipt['errors'][0]['code'] if receipt['errors'] else 'VALID'
    assert actual == expected, (name, expected, receipt, run.stderr.decode(errors='replace'))
    assert run.returncode == (0 if expected == 'VALID' else 1)
    results.append({'case': name, 'command': command, 'cwd': str(ROOT), 'exit_status': run.returncode,
                    'expected': expected, 'actual': actual, 'elapsed_seconds': round(time.perf_counter()-start, 3)})
    print('PASS', name, expected)

check('control', base, positive, 'VALID')
bad = copy.deepcopy(base)
local = next(r for r in bad['records'] if r['family'] == 'declaration' and r['data'].get('name') == 'Local')
runner = next(r for r in bad['records'] if r['family'] == 'declaration' and r['data'].get('name') == 'Runner')
local['data']['owner']['id'] = runner['id']
check('wrong-owner', bad, positive, 'OWNER')
bad = copy.deepcopy(base)
file = next(r['data'] for r in bad['records'] if r['family'] == 'file' and r['data']['semantic_inclusion'] == 'SELECTED')
file['inventory'] = {'status': 'UNOBSERVABLE', 'categories': [{'category': row['category'], 'reason': 'SOURCE_UNAVAILABLE'} for row in file['inventory']['categories']]}
check('selected-unobservable', bad, positive, 'SEMANTIC_STATE')
bad = copy.deepcopy(base)
file = next(r['data'] for r in bad['records'] if r['family'] == 'file' and r['data']['semantic_inclusion'] == 'SELECTED')
row = file['inventory']['categories'][0]
row['observed'] += 1; row['unavailable'] += 1
row['reasons'] = [{'code': 'UNSUPPORTED_NATIVE_FACT', 'count': 1}]
check('required-unavailable-count', bad, positive, 'SEMANTIC_STATE')
bad = json.loads((partial/'native.json').read_bytes())
bad['analysis']['semantic_status'] = 'COMPLETE'
check('false-complete', bad, partial, 'SEMANTIC_STATE')
bad = copy.deepcopy(base); bad['records'].append(bad['records'][0])
check('duplicate', bad, positive, 'DUPLICATE')
check('truncated', (positive/'native.json').read_bytes()[:-1], positive, 'SHAPE')
(output/'execution.json').write_text(json.dumps({'status': 'PASS', 'cases': results}, indent=2)+'\n')
print('Evidence:', output)
