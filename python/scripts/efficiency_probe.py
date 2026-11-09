"""Bounded inert mechanism observations, not a benchmark or release gate."""
import argparse
import json
import sys
import time
from pathlib import Path
from unittest.mock import patch

ROOT = Path(__file__).resolve().parents[1]
sys.dont_write_bytecode = True
sys.path.insert(0, str(ROOT / 'src'))
from m2m_python_parser import common as c
from m2m_python_parser.intake import capture, CapturedSource
from m2m_python_parser.native import NativeIndex, analyze
from m2m_python_parser.relationships import RelationshipIndex


def observe(output):
    output.mkdir(parents=True, exist_ok=False)
    identity = c.validator_identity()
    fixture = json.loads((ROOT / 'tests/fixtures/wp3_sources.json').read_bytes())
    entries = [(f['path'], f['role'], f['text'].encode()) for f in fixture['files']]
    original = RelationshipIndex.provenance
    counts = {'relationship_provenance': 0}
    def provenance(self, *args):
        counts['relationship_provenance'] += 1
        return original(self, *args)
    with patch.object(RelationshipIndex, 'provenance', provenance):
        bundle, expected = analyze(fixture['repository'], entries)
    raw = c.canonical(bundle)
    (output / 'fixture-bundle.json').write_bytes(raw)
    with patch.object(c, 'site_identity', wraps=c.site_identity) as calls:
        c.read_neutral(raw, expected)
        counts['reader_site_identity'] = calls.call_count
    counts['distinct_sites'] = len({r['site']['id'] for r in bundle['relations']})
    counts['framework_candidates'] = len(bundle['framework_candidates'])
    # Warm library/metaschema state equally; ordinary observations, no profiler.
    timings = []
    for _ in range(3):
        started = time.perf_counter_ns()
        c.read_neutral(raw, expected)
        timings.append((time.perf_counter_ns() - started) // 1000)
    hits = []
    for size in (4, 8, 12):
        text = 'def f(): pass\nclass C:\n' + '    x = f\n' * size + '    x()\n'
        native = NativeIndex('efficiency-hit', capture('efficiency-hit', [('app.py', 'APPLICATION', text.encode())]), c.provider_context())
        native.solve()
        source, call = native.calls[0]
        scope = native.indices[source.record['id']].at[call]
        value = native.expression(call.func, scope)
        c.check(value.known == {c.entity_identity(source.record['id'], 'EXECUTABLE', [0, 13])} and not value.causes, 'hit oracle')
        span = CapturedSource.span
        spans = []
        def count_span(self, node):
            spans.append(1)
            return span(self, node)
        before = native.read_work
        with patch.object(CapturedSource, 'span', count_span):
            c.check(native.expression(call.func, scope) == value, 'memo changed answer')
        hits.append({'stores': size, 'span_calls': len(spans), 'expanded_reads': native.read_work - before})
    result = {'identity': identity, 'fixture_sha256': c.digest((ROOT / 'tests/fixtures/wp3_sources.json').read_bytes()),
              'counts': counts, 'class_hits': hits, 'reader_microseconds': timings,
              'timing_scope': 'Three warm unprofiled reads of one existing multi-file fixture; OS cache uncontrolled; no threshold',
              'bundle_sha256': c.digest(raw), 'bundle_bytes': len(raw)}
    (output / 'observations.json').write_bytes(c.canonical(result))
    print(json.dumps(result, indent=2))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('output', type=Path)
    observe(parser.parse_args().output)
