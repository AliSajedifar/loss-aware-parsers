"""Small local execution bindings; evidence, not signatures or attestation."""
from pathlib import Path

from . import common as c

ROOT = Path(__file__).resolve().parents[2]


def file_record(path, *, relative_to=None):
    path = Path(path)
    raw = path.read_bytes()
    return {'path': path.relative_to(relative_to).as_posix() if relative_to else str(path.resolve()),
            'byte_length': len(raw), 'sha256': c.digest(raw)}


def binding(rows, **descriptors):
    material = {'files': rows, **descriptors}
    return {**material, 'sha256': c.digest(c.canonical(material))}


def production_binding(root=ROOT):
    root = Path(root)
    paths = [*root.joinpath('src/m2m_python_parser').glob('*.py'), root / 'wp1.py', root / 'requirements-wp1.txt',
             root / 'scripts/prepare_capture.py', root / 'scripts/read_package.py']
    return binding([file_record(p, relative_to=root) for p in sorted(paths)],
                   runtime_and_validator=c.validator_identity())


def expectation_digest(value):
    """Type-tag the existing private census (including bytes and tuples)."""
    def encode(item):
        if isinstance(item, bytes):
            return ['bytes', item.hex()]
        if isinstance(item, (list, tuple)):
            return [type(item).__name__, [encode(v) for v in item]]
        if isinstance(item, dict):
            return ['dict', [[k, encode(v)] for k, v in sorted(item.items())]]
        c.check(type(item) in {str, int, bool}, 'unsupported expectation ingredient')
        return [type(item).__name__, item]
    return c.digest(c.canonical(encode(value)))


def run_binding(production, request_raw, entries, provenance, bundle, expectations):
    return {'production': production, 'request_sha256': c.digest(request_raw),
            'request_bytes': len(request_raw),
            'inputs': [{'path': p, 'role': role, 'sha256': c.digest(raw), 'byte_length': len(raw)}
                       for p, role, raw in sorted(entries)],
            'custody_sha256': c.digest(provenance or b''),
            'expectations_sha256': expectation_digest(expectations),
            'repository': bundle['analysis']['repository'],
            'interpretation': bundle['analysis']['interpretation'],
            'provider_context': bundle['analysis']['provider_context'],
            'capacity': bundle['analysis']['capacity']}


def member_records(blobs):
    return [{'member': name, 'sha256': c.digest(raw), 'byte_length': len(raw)}
            for name, raw in sorted(blobs.items())]


def reuse_publication(directory, record, required_binding):
    """Same-owner exact-byte reuse. Never an independent receiving reader API.

    The caller must retain the successful CLI execution record and its intended
    input/build binding. An embedded PASS or a self-consistent manifest alone
    cannot supply this evidence. Missing/incompatible proof is an explicit error.
    """
    c.check(type(record) is dict and record.get('outcome') == 'PUBLISHED', 'successful publication evidence required')
    c.check(record.get('binding') == required_binding, 'publication input/production binding mismatch')
    production = required_binding['production']
    c.check(production == production_binding() and record.get('production_after') == production,
            'publication source drift or stale production evidence')
    proof = record.get('publication', {})
    c.check(proof.get('status') == 'SERIALIZED_AUDIT_AND_FINAL_ENVELOPE_PASS' and
            proof.get('validator') == c.validator_identity() and
            proof.get('expectations_sha256') == required_binding['expectations_sha256'] and
            proof.get('capacity') == required_binding['capacity'], 'incompatible publication proof')
    blobs = c._package_blobs(directory, required_binding['capacity'])
    c.check(member_records(blobs) == proof.get('members'), 'stale exact-byte publication proof')
    report = c.strict_json(blobs['validation-report.json'])
    c.check(report == proof.get('report') and report['status'] == 'VALID' and
            report['bundle_sha256'] == c.digest(blobs['semantic-bundle.json']) and
            report['validator'] == proof['validator'] and
            report['independent_input_inventory'] == report['independent_source_census'] == 'PASS',
            'publication report binding')
    return c.strict_json(blobs['semantic-bundle.json']), {
        'assurance': 'REUSED_EXACT_BYTE_VALIDATION', 'report': report,
        'receiving_boundary_validation': 'NOT_PERFORMED_BY_REUSE', 'members': member_records(blobs)}


def compare_witness(publication, witness):
    c.check(publication.get('outcome') == 'PUBLISHED' and
            publication.get('publication', {}).get('status') == 'SERIALIZED_AUDIT_AND_FINAL_ENVELOPE_PASS',
            'validated A publication required')
    c.check(witness.get('kind') == 'SEMANTIC_DIGEST_WITNESS' and witness.get('release') == 'NON_RELEASE' and
            witness.get('validation') == 'NOT_VALIDATED' and witness.get('deliverable_package') is False,
            'non-deliverable B witness required')
    c.check(witness.get('binding') == publication.get('binding'), 'witness input/build/expectation mismatch')
    c.check(publication.get('production_after') == witness.get('production_after') == publication['binding']['production'],
            'witness execution source drift')
    semantic = next(r for r in publication['publication']['members'] if r['member'] == 'semantic-bundle.json')
    c.check(witness.get('semantic') == {k: semantic[k] for k in ('sha256', 'byte_length')}, 'witness semantic bytes mismatch')
    return {'claim': 'SEMANTIC_BYTE_REPEATABILITY', 'status': 'PASS',
            'full_package_AB_publication_equality': 'NOT_CLAIMED'}
