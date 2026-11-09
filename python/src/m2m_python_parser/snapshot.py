"""Offline full-tree inventory and verified immutable Git-source intake.

Preparation enumerates an adopted tree once. Saved raw tree objects are a
hash-verifiable path proof, not a trusted path-list substituted for a Git tree.
Final analyses reuse bytes/proofs and recompute all AST and semantic results.
"""
import ast
import base64
from collections import Counter
from pathlib import Path

from . import common as c
from .git_intake import GitReader, OID
from .intake import capture

POLICY = "authored-python-full-snapshot-v2-tests-module"
EXCLUDED_COMPONENTS = {".git", ".venv", "venv", "env", ".env", ".envs", "__pycache__",
    "node_modules", "vendor", "vendored", "third_party", "third-party", ".tox", ".nox"}


def tree_items(raw, oid_length):
    offset = 0
    while offset < len(raw):
        space, nul = raw.find(b" ", offset), raw.find(b"\0", offset)
        c.check(offset < space < nul, "malformed raw Git tree")
        try:
            mode = raw[offset:space].decode('ascii')
        except UnicodeError as error:
            raise c.CoreError('malformed raw Git tree mode') from error
        name = raw[space+1:nul]
        end = nul + 1 + oid_length // 2
        c.check(end <= len(raw) and name and b"/" not in name, "malformed raw Git tree entry")
        yield mode, name, raw[nul+1:end].hex()
        offset = end


def enumerate_objects(reader, tree, cap):
    pending, objects, total = [tree], {}, 0
    while pending:
        selected = sorted(set(pending) - objects.keys())
        pending = []
        if not selected:
            break
        c.check(len(objects) + len(selected) <= cap.tree_entries, "tree object count capacity")
        bodies = reader.objects(selected, "tree", per_object_bound=cap.tree_bytes, total_bound=cap.tree_bytes-total)
        for oid, raw in zip(selected, bodies):
            objects[oid] = base64.b64encode(raw).decode("ascii")
            total += len(raw)
            for mode, _, child in tree_items(raw, len(tree)):
                if mode == "40000":
                    pending.append(child)
    return objects


def proven_entries(tree, objects, cap):
    c.check(type(objects) is dict and len(objects) <= cap.tree_entries, "tree proof object capacity")
    decoded, total = {}, 0
    for oid, encoded in objects.items():
        c.check(OID.fullmatch(oid) is not None and len(oid) == len(tree), "tree proof OID")
        raw = _proof_bytes(encoded, 'tree proof object')
        total += len(raw)
        c.check(total <= cap.tree_bytes and c.git_object_id("tree", raw, len(tree)) == oid, "tree proof identity/capacity")
        decoded[oid] = raw
    pending, result, visited = [(b"", tree)], [], set()
    while pending:
        prefix, oid = pending.pop()
        c.check(oid in decoded, "missing raw tree proof object")
        visited.add(oid)
        names = set()
        for mode, name, child in tree_items(decoded[oid], len(tree)):
            c.check(name not in names, "duplicate raw tree name")
            names.add(name)
            path = prefix + name
            row = {"path_base64": base64.b64encode(path).decode("ascii"), "mode": mode, "oid": child}
            try:
                row["path"] = path.decode("utf-8")
                c.value_guard(row["path"])
            except (UnicodeError, c.CoreError):
                row["path"] = ""
            result.append(row)
            c.check(len(result) <= cap.tree_entries, "tree entry capacity exceeded")
            if mode == "40000":
                pending.append((path+b"/", child))
    c.check(visited == set(decoded), "extraneous tree proof object")
    return sorted(result, key=lambda r: base64.b64decode(r["path_base64"]))


def disposition(row, roots, excluded):
    path, mode = row["path"], row["mode"]
    if mode == "40000":
        return {"disposition": "DIRECTORY"}
    if mode not in {"100644", "100755"}:
        return {"disposition": "SYMLINK" if mode == "120000" else "GITLINK" if mode == "160000" else "NONREGULAR"}
    if not path or any(x in {"", ".", ".."} for x in path.split("/")) or "\\" in path or ":" in path or any(ord(x)<32 or ord(x)==127 for x in path):
        return {"disposition": "UNSAFE_PATH"}
    parts = path.lower().split("/")
    if any(p in EXCLUDED_COMPONENTS or p.startswith(".env") for p in parts) or parts[-1] in {"secrets.py", "secrets_local.py"}:
        return {"disposition": "EXCLUDED_ENVIRONMENT_SECRET_VENDOR"}
    if any(path == p.rstrip("/") or path.startswith(p.rstrip("/")+"/") for p in excluded):
        return {"disposition": "EXCLUDED_PAYLOAD_POLICY"}
    if not path.endswith((".py", ".pyi")):
        return {"disposition": "NON_PYTHON"}
    c.logical_path(path)
    name = parts[-1]
    if path.endswith(".pyi"):
        role = "RESOLUTION_ONLY"
    elif "migrations" in parts:
        role = "MIGRATION"
    elif "tests" in parts or "test" in parts or "fixtures" in parts or name.startswith("test_") or name.endswith("_test.py") or name in {"conftest.py", "tests.py"}:
        role = "TEST"
    elif "management" in parts or name == "manage.py":
        role = "MANAGEMENT"
    elif any(p in {"settings", "config", "configuration"} for p in parts) or name in {"settings.py", "setup.py", "config.py", "wsgi.py", "asgi.py"}:
        role = "CONFIGURATION"
    else:
        role = "APPLICATION"
    outside = not any(r == "." or path.startswith(r+"/") for r in roots)
    return {"disposition": "ADMITTED", "role": role, "outside_seed_roots": outside,
            "root_decision": "REPOSITORY_ROOT_FALLBACK_FOR_AUTHORED_SOURCE" if outside else "ADOPTED_IMPORT_ROOT"}


CONTEXT_POLICY = "SOURCE_APPCONFIG_PROOF_AT_ANALYSIS_V2"


def static_context(sources, roots):
    """Retain written hints without promoting them to supplied app authority.

    AppConfig labels (including defaults) are derived once by RelationshipIndex
    from the native binding/guard evidence during analysis. Prepared bytes never
    bypass that proof. Arbitrary *APPS lists cannot qualify an app registry.
    """
    context = c.provider_context({"roots": roots, "precedence": "UNKNOWN", "unavailable": []})
    evidence = []
    for source in sources:
        if source.tree is None:
            continue
        for node in ast.walk(source.tree):
            if isinstance(node, (ast.Assign, ast.AnnAssign)):
                targets = node.targets if isinstance(node, ast.Assign) else [node.target]
                if any(isinstance(t, ast.Name) and t.id.endswith("APPS") for t in targets):
                    evidence.append({"path": source.record["path"], "span": source.span(node),
                        "basis": "WRITTEN_APP_CONFIGURATION_NOT_AUTHORITY",
                        "literal_strings": [n.value for n in ast.walk(node.value)
                            if isinstance(n, ast.Constant) and isinstance(n.value, str)] if node.value else []})
    return context, c.framework_context(), {"policy": CONTEXT_POLICY, "evidence": evidence,
        "unevaluated": [], "qualification": "SOURCE_APPCONFIG_REQUIRES_NATIVE_PROOF_NOT_RUNTIME_REGISTRY"}


def _proof_bytes(value, label):
    c.check(type(value) is str, label + ' must be a base64 string')
    try:
        return base64.b64decode(value, validate=True)
    except (ValueError, UnicodeError) as error:
        raise c.CoreError(label + ' must be valid base64') from error


def _proof_fields(proof):
    c.check(type(proof) is dict and {'commit', 'tree', 'commit_bytes_base64', 'tree_objects'} <= set(proof),
            'snapshot proof requires commit, tree, commit_bytes_base64, tree_objects')
    c.check(all(type(proof[k]) is str and OID.fullmatch(proof[k]) for k in ('commit', 'tree'))
            and len(proof['commit']) == len(proof['tree']), 'snapshot proof commit/tree OIDs')
    c.check(type(proof['tree_objects']) is dict, 'snapshot proof tree_objects must be an object')
    return _proof_bytes(proof['commit_bytes_base64'], 'snapshot proof commit_bytes_base64')


def _payload_prefixes(value):
    c.check(type(value) is list and all(type(p) is str and p and not p.startswith('/')
            and all(x not in {'', '..', '.'} for x in p.split('/')) for p in value),
            'snapshot.exclude_prefixes must be an array of relative payload prefixes')


def _snapshot_spec(spec, *, preparing=False):
    required = {'object_store', 'commit', 'tree'}
    policy_fields = {'roots', 'exclude_prefixes', 'policy', 'tree_proof'}
    c.check(type(spec) is dict and required <= set(spec) <= required | policy_fields,
            'snapshot descriptor requires object_store, commit, and tree')
    c.check(type(spec['object_store']) is str and bool(spec['object_store']),
            'snapshot.object_store must be a nonempty path string')
    c.check(all(type(spec[k]) is str and OID.fullmatch(spec[k]) for k in ('commit', 'tree'))
            and len(spec['commit']) == len(spec['tree']), 'snapshot commit/tree require full equal-length OIDs')
    if preparing:
        c.check({'roots', 'exclude_prefixes', 'policy'} <= set(spec) and spec['policy'] == POLICY,
                'snapshot preparation requires roots, exclude_prefixes, and the supported policy')
    if 'roots' in spec:
        c.provider_context({'roots': spec['roots'], 'precedence': 'UNKNOWN', 'unavailable': []})
    if 'exclude_prefixes' in spec:
        _payload_prefixes(spec['exclude_prefixes'])
    if 'policy' in spec:
        c.check(type(spec['policy']) is str and spec['policy'] == POLICY, 'snapshot policy must be the supported policy string')
    if 'tree_proof' in spec:
        c.check(type(spec['tree_proof']) is str and bool(spec['tree_proof']), 'snapshot.tree_proof must be a nonempty path string')


def inventory_tree(spec, destination, cap):
    _snapshot_spec(spec)
    reader=GitReader(spec['object_store'],cap)
    commit,=reader.objects([spec['commit']], 'commit')
    c.check(commit.split(b'\n',1)[0]==b'tree '+spec['tree'].encode(), 'snapshot adopted tree mismatch')
    trees=enumerate_objects(reader,spec['tree'],cap)
    proof={'commit':spec['commit'],'tree':spec['tree'],'commit_bytes_base64':base64.b64encode(commit).decode(),'tree_objects':trees}
    rows=proven_entries(spec['tree'],trees,cap)
    destination=Path(destination); destination.mkdir(parents=True,exist_ok=False)
    (destination/'tree-proof.json').write_bytes(c.canonical(proof))
    (destination/'tree-entries.json').write_bytes(c.canonical(rows))
    (destination/'tree-costs.json').write_bytes(c.canonical({'git_version':reader.version,'commands':reader.commands}))
    return proof


def prepare(request, destination, cap):
    c.check(type(request) is dict and set(request) == {"repository","snapshot","capacity"}, "snapshot preparation fields: repository, snapshot, capacity required")
    c.check(type(request['repository']) is str and bool(request['repository']), 'snapshot preparation repository must be a nonempty string')
    spec=request["snapshot"]
    _snapshot_spec(spec, preparing=True)
    if 'tree_proof' in spec:
        proof_path=Path(spec['tree_proof'])
        c.check(proof_path.stat().st_size<=cap.tree_bytes*4,'tree proof file capacity')
        proof=c.strict_json(proof_path.read_bytes())
        commit = _proof_fields(proof)
        c.check(proof['commit']==spec['commit'] and proof['tree']==spec['tree'],'tree proof pins')
        c.check(c.git_object_id('commit',commit,len(spec['commit']))==spec['commit'],'tree proof commit integrity')
        trees=proof['tree_objects']
    reader=GitReader(spec["object_store"],cap)
    if 'tree_proof' not in spec:
        commit,=reader.objects([spec["commit"]],"commit")
        trees=enumerate_objects(reader,spec["tree"],cap)
    c.check(commit.split(b'\n',1)[0]==b'tree '+spec["tree"].encode(), "snapshot adopted tree mismatch")
    rows=proven_entries(spec["tree"],trees,cap)
    for row in rows:
        row.update(disposition(row,spec["roots"],spec["exclude_prefixes"]))
    destination=Path(destination); destination.mkdir(parents=True,exist_ok=False)
    # Full candidate/disposition inventory exists before reading source blobs or parsing.
    (destination/'presemantic-inventory.json').write_bytes(c.canonical({"policy":POLICY,"entries":rows}))
    selected=[r for r in rows if r['disposition']=='ADMITTED']
    c.check(0<len(selected)<=cap.files,"admitted source file capacity")
    blobs=reader.objects([r['oid'] for r in selected],'blob')
    c.check(sum(map(len,blobs))<=cap.source_bytes,"admitted byte capacity")
    raw_dir=destination/'raw'; raw_dir.mkdir()
    entries=[]
    for row,raw in zip(selected,blobs):
        generated = any(marker in raw[:512].lower() for marker in (b'# generated by',b'# automatically generated',b'# auto-generated',b'# generated code'))
        row.update(sha256=c.digest(raw),byte_length=len(raw),generated_header=generated)
        if generated and row['role']=='APPLICATION': row['role']='GENERATED'
        blob_path=raw_dir/row['oid']
        if not blob_path.exists(): blob_path.write_bytes(raw)
        entries.append((row['path'],row['role'],raw))
    roots=list(spec['roots'])
    if any(r['outside_seed_roots'] for r in selected) and '.' not in roots: roots.append('.')
    sources=capture(request['repository'],entries,origin='RAW_GIT',capacity=cap)
    context,framework,evidence=static_context(sources,roots)
    inventory={"repository":request['repository'],"commit":spec['commit'],"tree":spec['tree'],
        "commit_bytes_base64":base64.b64encode(commit).decode(),"tree_objects":trees,
        "policy":POLICY,"root_seeds":spec['roots'],"exclude_prefixes":spec['exclude_prefixes'],
        "entries":rows,"provider_context":context,"framework_context":framework,"context_evidence":evidence}
    raw=c.canonical(inventory); (destination/'inventory.json').write_bytes(raw)
    prepared={"repository":request['repository'],"capacity":cap.record(),"prepared_snapshot":{
        "inventory":str((destination/'inventory.json').resolve()),"inventory_sha256":c.digest(raw),"raw_directory":str(raw_dir.resolve())}}
    (destination/'request.json').write_bytes(c.canonical(prepared))
    (destination/'preparation-costs.json').write_bytes(c.canonical({"git_version":reader.version,"commands":reader.commands,
        "input_files":len(selected),"input_bytes":sum(map(len,blobs)),"dispositions":dict(Counter(r['disposition'] for r in rows))}))
    return prepared


def load_prepared(request, cap):
    c.check(type(request) is dict and set(request)=={'repository','capacity','prepared_snapshot'},'prepared request fields: repository, capacity, prepared_snapshot required')
    c.check(type(request['repository']) is str and bool(request['repository']), 'prepared repository must be a nonempty string')
    spec=request['prepared_snapshot']
    c.check(type(spec) is dict and set(spec)=={'inventory','inventory_sha256','raw_directory'},'prepared inventory descriptor requires inventory, inventory_sha256, raw_directory')
    c.check(all(type(spec[k]) is str and bool(spec[k]) for k in spec), 'prepared inventory descriptor fields must be nonempty strings')
    c.check(len(spec['inventory_sha256']) == 64 and OID.fullmatch(spec['inventory_sha256']), 'prepared inventory_sha256 must be a lowercase SHA256')
    path=Path(spec['inventory']); c.check(path.stat().st_size<=cap.tree_bytes*4,'inventory capacity')
    raw=path.read_bytes(); c.check(c.digest(raw)==spec['inventory_sha256'],'inventory digest mismatch')
    inv=c.strict_json(raw)
    required = {'repository', 'policy', 'root_seeds', 'exclude_prefixes', 'entries',
                'provider_context', 'framework_context', 'context_evidence'}
    c.check(type(inv) is dict and required <= set(inv), 'prepared inventory fields')
    commit = _proof_fields(inv)
    c.check(type(inv['context_evidence']) is dict, 'prepared context_evidence must be an object')
    c.provider_context({'roots': inv['root_seeds'], 'precedence': 'UNKNOWN', 'unavailable': []})
    _payload_prefixes(inv['exclude_prefixes'])
    c.check(type(inv['entries']) is list and len(inv['entries']) <= cap.tree_entries, 'prepared entries must be an array within capacity')
    for row in inv['entries']:
        c.check(type(row) is dict and {'path', 'path_base64', 'mode', 'oid', 'disposition'} <= set(row), 'prepared entry fields')
        c.check(all(type(row[k]) is str for k in ('path', 'path_base64', 'mode', 'oid', 'disposition')), 'prepared entry fields must be strings')
        if row['disposition'] == 'ADMITTED':
            c.check({'role', 'sha256', 'byte_length', 'generated_header', 'outside_seed_roots', 'root_decision'} <= set(row), 'prepared admitted entry fields')
            c.check(type(row['byte_length']) is int and row['byte_length'] >= 0 and type(row['sha256']) is str
                    and type(row['role']) is str and type(row['generated_header']) is bool
                    and type(row['outside_seed_roots']) is bool and type(row['root_decision']) is str,
                    'prepared admitted entry field types')
    c.check(inv.get('context_evidence', {}).get('policy') == CONTEXT_POLICY and inv['framework_context'] == c.framework_context(), 'prepared context interpretation requires regeneration')
    c.check(inv['repository']==request['repository'] and inv['policy']==POLICY,'prepared repository/policy')
    c.check(c.git_object_id('commit',commit,len(inv['commit']))==inv['commit'] and commit.split(b'\n',1)[0]==b'tree '+inv['tree'].encode(),'prepared commit/tree proof')
    proven=proven_entries(inv['tree'],inv['tree_objects'],cap)
    c.check(len(proven)==len(inv['entries']),'tree inventory population')
    entries,provenance=[],[]
    for proof,row in zip(proven,inv['entries']):
        c.check(all(row[k]==v for k,v in proof.items()),'tree inventory path/mode/OID proof')
        decision=disposition(proof,inv['root_seeds'],inv['exclude_prefixes'])
        c.check(row['disposition']==decision['disposition'],'tree disposition mismatch')
        if row['disposition']!='ADMITTED': continue
        c.check(len(entries)<cap.files,'prepared source count capacity')
        source=Path(spec['raw_directory'])/row['oid']
        c.check(source.stat().st_size<=cap.file_bytes,'prepared file capacity')
        data=source.read_bytes()
        c.check(len(data)==row['byte_length'] and c.digest(data)==row['sha256'] and c.git_object_id('blob',data,len(row['oid']))==row['oid'],'prepared raw Git blob custody')
        generated=any(marker in data[:512].lower() for marker in (b'# generated by',b'# automatically generated',b'# auto-generated',b'# generated code'))
        c.check(row['generated_header']==generated, 'generated-header source evidence')
        c.check(row['role']==decision['role'] or row['role']=='GENERATED' and decision['role']=='APPLICATION' and row['generated_header'],'prepared source role')
        c.check(all(row[k]==v for k,v in decision.items() if k!='role'), 'prepared role/root disposition')
        entries.append((row['path'],row['role'],data))
        provenance.append({"path":row['path'],"role":row['role'],"mode":row['mode'],"blob_id":row['oid'],"sha256":row['sha256'],"byte_length":len(data)})
    c.check(entries and sum(len(data) for _,_,data in entries)<=cap.source_bytes,'prepared total source capacity')
    custody=c.canonical({'commit':inv['commit'],'tree':inv['tree'],'entries':sorted(provenance,key=lambda r:r['path'].encode())})
    context = c.provider_context(inv['provider_context'])
    admitted_names = {(c.file_root(p, context), c.rooted_module_name(p, context)) for p, _, _ in entries}
    # The verified full inventory can know a regular initializer exists even
    # when policy excludes it. That is not proof of an implicit namespace.
    blockers = {(r['root'], r['module']): r for r in context['unavailable']}
    for row in inv['entries']:
        path = row.get('path', '')
        if row['disposition'] == 'ADMITTED' or not path.endswith(('/__init__.py', '/__init__.pyi')):
            continue
        if row['disposition'] in {'DIRECTORY', 'UNSAFE_PATH'}:
            continue
        if not any(root == '.' or path.startswith(root + '/') for root in context['roots']):
            continue  # Outside the selected import-root universe, not a provider.
        root = c.file_root(path, context); name = c.rooted_module_name(path, context)
        if name and all(p.isidentifier() for p in name.split('.')) and (root, name) not in admitted_names:
            blockers.setdefault((root, name), {'root': root, 'module': name, 'cause': 'EXCLUDED_CAPTURE'})
    context['unavailable'] = list(blockers.values())
    context = c.provider_context(context)  # Preserve the existing explicit bound.
    return entries,custody,context,inv['framework_context'],{"verified_inventory_sha256":c.digest(raw),"tree_enumeration":"REUSED_HASH_VERIFIED_RAW_TREE_PROOF","network":"OFFLINE"}
