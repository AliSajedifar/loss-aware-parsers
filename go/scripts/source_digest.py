"""Bind source paths and bytes without timestamps, caches, or absolute locations."""
import hashlib
import pathlib
import sys

GO_PRODUCTION_SELECTION = 'go-production-source-v2'
GO_TEST_SELECTION = 'go-test-source-v1'
# Inspected build inputs: no go:embed, cgo, assembly or generated non-Go inputs
# currently exist. Add embedded inputs here if introduced, even *_test.go assets.
GO_EXTRA_INPUTS = ()
GO_BUILD_SUFFIXES = {'.go', '.s', '.S', '.c', '.h', '.cc', '.cpp', '.cxx', '.m', '.mm', '.f', '.F', '.for', '.f90', '.syso'}

def selected_digest(root, paths, version):
    root = pathlib.Path(root)
    h = hashlib.sha256((version+'\n').encode())
    for p in sorted(set(paths), key=lambda p: p.relative_to(root).as_posix().encode()):
        name, data = p.relative_to(root).as_posix().encode(), p.read_bytes()
        h.update(str(len(name)).encode()+b':'+name+str(len(data)).encode()+b':'+data)
    return h.hexdigest()

def go_production_digest(root, extra_inputs=GO_EXTRA_INPUTS):
    root = pathlib.Path(root)
    paths = [p for p in root.rglob('*') if p.is_file() and
             (p.name in {'go.mod', 'go.sum'} or
              p.suffix in GO_BUILD_SUFFIXES and not p.name.endswith('_test.go'))]
    paths.extend(root/p for p in extra_inputs)
    return selected_digest(root, paths, GO_PRODUCTION_SELECTION)

def go_provenance(root):
    root = pathlib.Path(root)
    return {'selection': GO_PRODUCTION_SELECTION, 'production_sha256': go_production_digest(root),
            'test_selection': GO_TEST_SELECTION,
            'test_sha256': selected_digest(root, root.rglob('*_test.go'), GO_TEST_SELECTION)}

def digest(root):
    """Legacy unversioned selection. Retained for historical audit and Java binding."""
    root = pathlib.Path(root)
    h = hashlib.sha256()
    for p in sorted((p for p in root.rglob('*') if p.is_file() and p.suffix in {'.go', '.java', '.mod', '.sum'}), key=lambda p: p.relative_to(root).as_posix().encode()):
        name = p.relative_to(root).as_posix().encode()
        data = p.read_bytes()
        h.update(str(len(name)).encode() + b':' + name + str(len(data)).encode() + b':' + data)
    return h.hexdigest()

if __name__ == '__main__':
    import argparse
    import json
    parser = argparse.ArgumentParser()
    parser.add_argument('root')
    parser.add_argument('--selection', choices=['legacy', 'go-production-source-v2'], default='legacy')
    args = parser.parse_args()
    print(json.dumps(go_provenance(args.root)) if args.selection == GO_PRODUCTION_SELECTION else digest(args.root))
