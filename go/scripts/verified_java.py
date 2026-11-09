"""Build once per source/dependency/toolchain state; verify bytes on every reuse."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import uuid
import re
from source_digest import digest

ROOT = Path(__file__).resolve().parents[1]
JARS = ('jackson-core-2.22.0.jar', 'jackson-databind-2.22.0.jar', 'jackson-annotations-2.22.jar')


def sha(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def class_hashes(directory):
    return {p.relative_to(directory).as_posix(): sha(p) for p in sorted(directory.rglob('*.class'))}


def verified_build(root=ROOT):
    root = Path(root)
    dependency_dir = Path(os.environ.get('GOPARSER_JAVA_DEPS', root/'.deps/java')).resolve()
    jars = [dependency_dir/n for n in JARS]
    missing = [str(p) for p in jars if not p.is_file()]
    if missing:
        raise RuntimeError('Missing pinned Java dependencies: '+', '.join(missing)+
                           '. Run the Maven dependency:copy-dependencies step in docs/USAGE.md.')
    try:
        compiler = subprocess.check_output(['javac', '-version'], stderr=subprocess.STDOUT, text=True).strip()
    except FileNotFoundError as error:
        raise RuntimeError('Missing javac. Install JDK 21 and put its bin directory on PATH (docs/USAGE.md).') from error
    binding = {'source_sha256': digest(root/'assembler/src/main/java'),
               'dependencies': {p.name: sha(p) for p in jars},
               'javac': compiler}
    if not re.fullmatch(r'javac 21(?:[.\s+-].*)?', compiler):
        raise RuntimeError('Java 21 compiler required')
    identity = hashlib.sha256(json.dumps(binding, sort_keys=True).encode()).hexdigest()
    builds = root/'assembler/target/verified'
    builds.mkdir(parents=True, exist_ok=True)
    # Never repair or overwrite an old build. A changed class set is not reusable.
    for directory in sorted(builds.glob(identity+'-*')):
        receipt = directory/'build.json'
        if receipt.is_file():
            prior = json.loads(receipt.read_bytes())
            actual = class_hashes(directory/'classes')
            if prior['binding'] == binding and actual and actual == prior['classes']:
                return _result(directory, jars, prior)
    directory = builds/(identity+'-'+uuid.uuid4().hex)
    classes = directory/'classes'
    classes.mkdir(parents=True)
    sources = sorted((root/'assembler/src/main/java').rglob('*.java'))
    command = ['javac', '--release', '21', '-encoding', 'UTF-8', '-cp', os.pathsep.join(map(str, jars)),
               '-d', str(classes), *map(str, sources)]
    subprocess.run(command, check=True)
    if digest(root/'assembler/src/main/java') != binding['source_sha256'] or any(sha(p) != binding['dependencies'][p.name] for p in jars):
        raise RuntimeError('Build inputs changed during compilation')
    receipt = {'binding': binding, 'classes': class_hashes(classes), 'command': command}
    if not receipt['classes']:
        raise RuntimeError('Compiler produced no classes')
    (directory/'build.json').write_text(json.dumps(receipt, indent=2)+'\n')
    return _result(directory, jars, receipt)


def _result(directory, jars, receipt):
    return {'classpath': os.pathsep.join(map(str, [directory/'classes', *jars])),
            'source_sha256': receipt['binding']['source_sha256'], 'receipt': str(directory/'build.json'),
            'receipt_sha256': sha(directory/'build.json')}


def check_java():
    try:
        version = subprocess.check_output(['java', '-version'], stderr=subprocess.STDOUT, text=True)
    except FileNotFoundError as error:
        raise RuntimeError('Missing java. Install JDK 21 and put its bin directory on PATH (docs/USAGE.md).') from error
    if not re.search(r'version "21(?:[.\s+"-])', version):
        raise RuntimeError('Java 21 runtime required; found '+version.splitlines()[0])


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest='action', required=True)
    commands.add_parser('build', help='Compile or reuse byte-verified Java classes')
    commands.add_parser('test', help='Compile and run the standalone CoreSelfTest harness')
    assemble = commands.add_parser('assemble', help='Assemble and validate serialized native bytes (PARTIAL may exit 0)')
    assemble.add_argument('facts_directory')
    assemble.add_argument('new_native_directory')
    commands.add_parser('validate', help='Reopen and validate all four native bundle members').add_argument('native_directory')
    validate = commands.add_parser('validate-file', help='Validate native bytes against input, without envelope validation')
    for name in ('input_json', 'native_json', 'new_validation_json'):
        validate.add_argument(name)
    parsed = vars(parser.parse_args(argv))
    action = parsed.pop('action')
    args = list(parsed.values())
    build = verified_build()
    if action == 'build':
        print(json.dumps(build))
        return 0
    cp = build['classpath']
    check_java()
    if action == 'test':
        tests = ROOT/'assembler/target'/('test-'+uuid.uuid4().hex)
        tests.mkdir()
        subprocess.run(['javac', '--release', '21', '-encoding', 'UTF-8', '-cp', cp, '-d', str(tests),
                        *map(str, sorted((ROOT/'assembler/src/test/java').rglob('*.java')))], check=True)
        command = ['java', '-cp', cp+os.pathsep+str(tests), 'org.mono2micro.goparser.CoreSelfTest',
                   str(ROOT/'runs'/('java-checks-'+uuid.uuid4().hex))]
    else:
        command = ['java', '-cp', cp, 'org.mono2micro.goparser.Main', action, *args]
        if action == 'assemble':
            command.append(build['source_sha256'])
    return subprocess.run(command).returncode


if __name__ == '__main__':
    try:
        raise SystemExit(main())
    except (OSError, RuntimeError, subprocess.CalledProcessError) as error:
        print(str(error), file=sys.stderr)
        raise SystemExit(1)
