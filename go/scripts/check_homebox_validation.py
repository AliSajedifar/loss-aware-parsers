"""Reject wrong function-type ownership using the actual compact witness bytes."""
import copy
import json
from verified_java import verified_build
import os
from pathlib import Path
import subprocess
import sys

root=Path(__file__).resolve().parents[1]
native=Path(sys.argv[1]); out=Path(sys.argv[2]);out.mkdir(parents=True,exist_ok=False)
bundle=json.loads((native/'native.json').read_bytes())
results=[]
build=verified_build(root)
for label,text in [('non_function_owner','int'),('fabricated_function_text','func(string) bool')]:
    mutant=copy.deepcopy(bundle)
    callback=next(r for r in mutant['records'] if r['family']=='declaration' and r['data'].get('name')=='Callback')
    callback['data']['type_text']=text
    path=out/(label+'.json');path.write_text(json.dumps(mutant,separators=(',',':')),encoding='utf-8')
    report=out/(label+'-validation.json')
    command=['java','-cp',build['classpath'],'org.mono2micro.goparser.Main','validate-file',str(native/'input.json'),str(path),str(report)]
    run=subprocess.run(command,capture_output=True,text=True)
    validation=json.loads(report.read_bytes())
    assert run.returncode==1 and validation['status']=='INVALID' and any(e['code']=='OWNER' for e in validation['errors']),validation
    results.append({'mutation':label,'command':command,'exit_status':run.returncode,'validation':validation})
(out/'results.json').write_text(json.dumps(results,indent=2)+'\n')
print('PASS: both wrong function-type owners rejected')
