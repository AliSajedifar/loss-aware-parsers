"""Run the actual source pipeline; retain per-stage commands, exits and timing."""
import argparse
import json
import os
from pathlib import Path
import subprocess
import time
import uuid
from source_digest import digest, go_provenance
from verified_java import verified_build
from owned_process import run_owned

ROOT = Path(__file__).resolve().parents[1]

def run_fixture(fixture, args, attempts=None):
    start_total = time.perf_counter()
    provenance = go_provenance(ROOT/'extractor')
    producer, assembler = provenance['production_sha256'], digest(ROOT/'assembler/src/main/java')
    attempt = (args.output_root or ROOT/'runs/v2')/fixture/('attempt-'+uuid.uuid4().hex)
    attempt = attempt.resolve()
    attempt.mkdir(parents=True)
    report = {'fixture': fixture, 'attempt': str(attempt), 'extractor_provenance': provenance, 'extractor_source_sha256': producer,
              'assembler_source_sha256': assembler, 'stages': [], 'status': 'RUNNING'}
    if attempts is not None:
        attempts.append(report)
    def save():
        (attempt/'execution.json').write_text(json.dumps(report, indent=2)+'\n')
    def stage(name, command):
        start = time.perf_counter()
        with (attempt/(name+'.log')).open('wb') as log:
            code = run_owned(command, cwd=ROOT, stdout=log, timeout=240)
        print((attempt/(name+'.log')).read_text(errors='replace'), end='', flush=True)
        report['stages'].append({'name': name, 'command': command, 'cwd': str(ROOT),
            'exit_status': code, 'elapsed_seconds': round(time.perf_counter()-start, 3)})
        save()
        if code:
            print(f'{name} exited {code}; retained {attempt}', flush=True)
            raise SystemExit(code if code>0 else 1)
    try:
        build_start = time.perf_counter()
        build = verified_build(ROOT)
        report['build_selection_seconds'] = time.perf_counter()-build_start
        report['java_build'] = build
        assert build['source_sha256'] == assembler
        prefix = ['wsl', '-d', args.distribution]
        if args.wsl_user:
            prefix += ['-u', args.wsl_user]
        prefix += ['--exec']
        linux_root = subprocess.check_output(prefix+['wslpath', '-a', str(ROOT)], text=True).strip()
        linux_attempt = subprocess.check_output(prefix+['wslpath', '-a', str(attempt)], text=True).strip()
        cp = build['classpath']
        for label in ['a', 'b'][:args.repeat]:
            facts, native = attempt/label/'facts', attempt/label/'native'
            linux_facts = linux_attempt+'/'+label+'/facts'
            stage(label+'-extract', prefix+['bash', linux_root+'/scripts/extract.sh', linux_root+'/tests/fixtures/'+fixture, linux_facts, producer, '-repository', 'fixture:'+fixture, '-revision', 'fixture-v1'])
            stage(label+'-assemble', ['java', '-cp', cp, 'org.mono2micro.goparser.Main', 'assemble', str(facts), str(native), assembler])
            if label == 'a' and (args.check_bundle or args.check_reassembly or args.repeat == 2):
                stage('a-validate', ['java', '-cp', cp, 'org.mono2micro.goparser.Main', 'validate', str(native)])
            stage(label+'-oracle', ['python', str(ROOT/'scripts/assert_fixture.py'), fixture, str(native)])
            report[label] = {'facts': str(facts), 'native': str(native), 'completion': json.loads((native/'complete.json').read_bytes())}
        if args.repeat == 2:
            stage('determinism', ['python', str(ROOT/'scripts/compare_runs.py'), str(attempt/'a'), str(attempt/'b')])
        if args.check_reassembly:
            replay = attempt/'java-reassembly'
            stage('java-reassembly', ['java', '-cp', cp, 'org.mono2micro.goparser.Main', 'assemble', str(attempt/'a/facts'), str(replay), assembler])
            for name in ['input.json', 'native.json', 'validation.json', 'complete.json']:
                if (replay/name).read_bytes() != (attempt/'a/native'/name).read_bytes():
                    raise RuntimeError('Java-only reassembly differs: '+name)
            report['reassembly_equal_files'] = ['input.json', 'native.json', 'validation.json', 'complete.json']
        report['status'] = 'PASS'; save()
        print('PASS real fixture:', fixture, '\nEvidence:', attempt)
    except BaseException:
        report['status'] = 'FAILED'; save(); raise
    finally:
        report['wrapper_total_seconds'] = time.perf_counter()-start_total
        save()
    return report

def main(argv=None):
    p = argparse.ArgumentParser()
    p.add_argument('fixtures', nargs='+')
    p.add_argument('--distribution', required=True, help='Existing WSL distribution')
    p.add_argument('--repeat', type=int, choices=[1, 2], default=1)
    p.add_argument('--check-reassembly', action='store_true')
    p.add_argument('--check-bundle', action='store_true')
    p.add_argument('--output-root', type=Path)
    p.add_argument('--result-json', type=Path, help='New file containing actual attempts; never inferred from directory listings')
    p.add_argument('--skip-build', action='store_true', help='Deprecated: reuse is always byte-verified')
    p.add_argument('--wsl-user', help='Existing account; omitted means distribution default')
    args = p.parse_args(argv)
    for fixture in args.fixtures:
        if Path(fixture).name != fixture or not (ROOT/'tests/fixtures'/fixture/'go.mod').is_file():
            p.error('fixture must name a checked-in module')
    results = []
    # Reserve the result path before work, preventing accidental overwrite.
    result_file = args.result_json.open('x', encoding='utf-8') if args.result_json else None
    try:
        for fixture in args.fixtures:
            run_fixture(fixture, args, results)
    finally:
        if result_file:
            with result_file:
                json.dump(results, result_file, indent=2)
                result_file.write('\n')
    return results

if __name__ == '__main__':
    main()
