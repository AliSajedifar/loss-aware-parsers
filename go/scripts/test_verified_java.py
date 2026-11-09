"""Real small compiler checks of receipt reuse and stale-input rejection."""
import os
import json
from unittest.mock import patch
from pathlib import Path
import shutil
import zipfile
import uuid
from verified_java import ROOT, JARS, verified_build as build


def verified_build(root):
    with patch.dict(os.environ, {"GOPARSER_JAVA_DEPS": str(root/".deps/java")}):
        return build(root)


def main():
    scratch = ROOT/'runs/repairs-v1'/('build-probe-'+uuid.uuid4().hex)
    source = scratch/'assembler/src/main/java/Hello.java'
    source.parent.mkdir(parents=True)
    source.write_text('public class Hello {}\n')
    (scratch/'.deps/java').mkdir(parents=True)
    for jar in JARS:
        shutil.copyfile(Path(os.environ.get('GOPARSER_JAVA_DEPS', ROOT/'.deps/java'))/jar, scratch/'.deps/java'/jar)
    first = verified_build(scratch)
    assert verified_build(scratch) == first, 'unchanged byte-bound build must be reused'
    classes = Path(first['classpath'].split(os.pathsep)[0])
    (classes/'Hello.class').write_bytes(b'corrupt')
    repaired = verified_build(scratch)
    assert repaired['receipt'] != first['receipt'], 'changed actual classes cannot reuse receipt'
    source.write_text('public class Hello { int changed; }\n')
    changed = verified_build(scratch)
    assert changed['source_sha256'] != first['source_sha256'], 'changed source requires new compilation'
    dependency = scratch/'.deps/java'/JARS[0]
    with zipfile.ZipFile(dependency,'a') as archive:
        archive.comment = b'isolated dependency binding probe'
    rebound = verified_build(scratch)
    assert rebound['receipt'] != changed['receipt'], 'dependency bytes participate in build binding'
    checks = ['unchanged build reused', 'corrupt class rejected', 'source bytes rebound', 'dependency bytes rebound']
    (scratch/'checks.json').write_text(json.dumps({'status':'PASS','checks':checks},indent=2)+'\n')
    print('PASS verified build:', ', '.join(checks), '\nEvidence:', scratch)


if __name__ == '__main__':
    main()
