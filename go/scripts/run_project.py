"""Analyze one user Go module through the existing extractor and verified assembler."""
import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import time

from owned_process import run_owned
from source_digest import go_provenance
from verified_java import check_java, verified_build

ROOT = Path(__file__).resolve().parents[1]


def inside(path, root):
    return path == root or root in path.parents


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__, epilog=
        'Exit 0: VALID/COMPLETE; 3: VALID/PARTIAL; 124: stage timeout; other nonzero: failure. '
        'Prepare dependencies explicitly first; see docs/USAGE.md. Git is not required.')
    parser.add_argument('module_root', type=Path, help='Directory containing go.mod')
    parser.add_argument('output', type=Path, help='New attempt directory outside the target repository')
    parser.add_argument('--repository-root', type=Path, help='Inventory root; defaults to module root')
    parser.add_argument('--repository', required=True, help='Caller-declared stable repository identity')
    parser.add_argument('--revision', required=True, help='Caller-declared revision or snapshot label; never inferred as a Git commit')
    parser.add_argument('--roles', type=Path, help='Optional existing source-role JSON; paths inside it are repository-relative')
    parser.add_argument('--cgo', action='store_true', help='Enable the existing cgo context; requires a Linux/amd64 C compiler')
    parser.add_argument('--distribution', help='Existing WSL distribution (required on Windows)')
    parser.add_argument('--wsl-user', help='Existing WSL account; omitted means that distribution default')
    parser.add_argument('--go-root', help='Existing Linux SDK directory (contains bin/go); overrides GOPARSER_GOROOT')
    parser.add_argument('--go-mod-cache', help='Prepared Linux module cache directory; overrides GOMODCACHE')
    parser.add_argument('--go-build-cache', help='Linux compilation cache directory; overrides GOCACHE')
    parser.add_argument('--timeout', type=int, default=1800, help='Deadline in seconds per extraction/assembly stage (default 1800)')
    parser.add_argument('--java-heap', default='2g', help='Maximum Java heap, positive integer plus m or g (default 2g)')
    args = parser.parse_args(argv)
    module = args.module_root.resolve()
    repository = (args.repository_root or module).resolve()
    output = args.output.resolve()
    roles = args.roles.resolve() if args.roles else None
    if not (module/'go.mod').is_file():
        parser.error('module root must contain go.mod')
    if not inside(module, repository):
        parser.error('module root must be inside repository root')
    if inside(output, repository) or inside(repository, output):
        parser.error('output and repository must be separate trees')
    if inside(ROOT, repository):
        parser.error('repository inventory must not contain the parser checkout; select your target source root')
    if output.exists():
        parser.error('output already exists; choose a new attempt directory')
    if roles and not roles.is_file():
        parser.error('roles must name an existing JSON file')
    if not args.repository.strip() or not args.revision.strip():
        parser.error('repository and revision must be nonempty caller declarations')
    if args.timeout <= 0 or not re.fullmatch(r'[1-9][0-9]*[mg]', args.java_heap):
        parser.error('timeout must be positive seconds and java-heap must be e.g. 512m or 2g')
    if os.name == 'nt' and not args.distribution:
        parser.error('Windows execution requires --distribution naming your existing WSL environment')
    if args.wsl_user and not args.distribution:
        parser.error('--wsl-user requires --distribution')
    environment = {name: value for name, value in [('GOPARSER_GOROOT', args.go_root),
        ('GOMODCACHE', args.go_mod_cache), ('GOCACHE', args.go_build_cache)] if value is not None}
    if any(not value.startswith('/') for value in environment.values()):
        parser.error('Go SDK/cache overrides must be absolute Linux paths, including when invoked from Windows')
    prefix = ['wsl', '-d', args.distribution] if args.distribution else []
    if args.wsl_user:
        prefix += ['-u', args.wsl_user]
    if prefix:
        # --exec preserves argv; WSL's default-shell route can consume Windows
        # backslashes and shell metacharacters in otherwise valid user paths.
        prefix += ['--exec']
    output.mkdir(parents=True)
    report = {'status': 'RUNNING', 'endpoint': 'NATIVE_BUNDLE', 'orchestration_exit': 1,
        'invocation': [sys.executable, str(Path(__file__).resolve()), *(sys.argv[1:] if argv is None else argv)],
        'caller_cwd': str(Path.cwd()), 'module_root': str(module), 'repository_root': str(repository),
        'repository': args.repository, 'declared_revision': args.revision,
        'provenance_note': 'Identity/revision are caller declarations; extractor binds and rechecks inventoried bytes/modes. No Git verification.',
        'distribution': args.distribution, 'wsl_user': args.wsl_user,
        'timeout_seconds': args.timeout, 'java_heap': args.java_heap, 'cgo': args.cgo,
        'roles': str(roles) if roles else None, 'go_environment_overrides': environment,
        'stages': [], 'path_conversions': []}
    began = time.perf_counter()

    def save():
        (output/'execution.json').write_text(json.dumps(report, indent=2)+'\n', encoding='utf-8')

    def linux(path):
        if not prefix:
            return str(path)
        command = prefix+['wslpath', '-a', str(path)]
        converted = subprocess.check_output(command, text=True).strip()
        if not converted.startswith('/'):
            raise RuntimeError('WSL path conversion failed: '+str(path))
        report['path_conversions'].append({'argv': command, 'result': converted})
        return converted

    def stage(name, command):
        start = time.perf_counter()
        with (output/(name+'.log')).open('wb') as log:
            code = run_owned(command, cwd=ROOT, stdout=log, timeout=args.timeout)
        report['stages'].append({'name': name, 'argv': command, 'cwd': str(ROOT),
            'exit_status': code, 'elapsed_seconds': round(time.perf_counter()-start, 3)})
        save()
        print(name+': '+str(code), flush=True)
        if code:
            report['orchestration_exit'] = code if code > 0 else 1
            raise RuntimeError(f'{name} failed; inspect {output/(name+".log")} and docs/USAGE.md troubleshooting')

    try:
        save()
        check_java()
        build = verified_build(ROOT)
        report['java_build'] = build
        report['extractor'] = go_provenance(ROOT/'extractor')
        command = prefix+['env', *[name+'='+value for name, value in environment.items()],
            'bash', linux(ROOT/'scripts/extract.sh'), linux(module), linux(output/'facts'),
            report['extractor']['production_sha256'], '-repository-root', linux(repository),
            '-repository', args.repository, '-revision', args.revision, '-cgo='+str(args.cgo).lower()]
        if roles:
            command += ['-roles', linux(roles)]
        stage('extract', command)
        stage('assemble', ['java', '-Xmx'+args.java_heap, '-cp', build['classpath'],
            'org.mono2micro.goparser.Main', 'assemble', str(output/'facts'), str(output/'native'), build['source_sha256']])
        completion = json.loads((output/'native/complete.json').read_bytes())
        validation = json.loads((output/'native/validation.json').read_bytes())
        report['semantic_status'] = completion['semantic_status']
        report['validation_status'] = validation['status']
        if validation['status'] != 'VALID' or completion['status'] != 'COMPLETE':
            raise RuntimeError('Native validation/transport gate failed')
        if completion['semantic_status'] not in ('COMPLETE', 'PARTIAL'):
            raise RuntimeError('Unknown native semantic status')
        report['status'] = 'VALID_'+completion['semantic_status']
        report['orchestration_exit'] = 3 if completion['semantic_status'] == 'PARTIAL' else 0
    except (OSError, RuntimeError, ValueError, KeyError, subprocess.SubprocessError) as error:
        report['status'], report['error'] = 'FAILED', str(error)
        print(str(error), file=sys.stderr)
    finally:
        if 'extractor' in report and report['extractor'] != go_provenance(ROOT/'extractor'):
            report['status'], report['orchestration_exit'] = 'EXTRACTOR_CHANGED', 1
        report['elapsed_seconds'] = round(time.perf_counter()-began, 3)
        save()
        print(str(output), flush=True)
    return report['orchestration_exit']


if __name__ == '__main__':
    raise SystemExit(main())
