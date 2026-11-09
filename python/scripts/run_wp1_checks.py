"""Explicit, execution-bound Parser runner; target programs remain inert data."""
import argparse
import importlib
import json
import sys
import time
import unittest
import uuid
from pathlib import Path

sys.dont_write_bytecode = True
ROOT = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT / 'src'), str(ROOT / 'tests')]


def main(argv=None):
    from m2m_python_parser import common as c, cli
    from m2m_python_parser.evidence import production_binding
    import check_support as support
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--parser-only', action='store_true')
    parser.add_argument('--historical-mixed', action='store_true', help='research-only option; rejected in public source')
    parser.add_argument('--lane', choices=['parser-default', 'parser-release'])
    parser.add_argument('--git-fixture-request')
    parser.add_argument('--real-sample-manifest', help='research-only option; rejected in public source')
    parser.add_argument('--scratch-root', type=Path)
    parser.add_argument('--detailed', action='store_true')
    parser.add_argument('selectors', nargs='*')
    args = parser.parse_args(argv)
    try:
        c.check(not args.historical_mixed, 'historical mixed checks are not included in the public source')
        c.check(not args.real_sample_manifest and args.lane != 'parser-release',
                'research release lane and saved-source campaign are not included in the public source')
        lane = args.lane or 'parser-default'
        declared = support.declared_ids(lane)
        c.check(len(set(args.selectors)) == len(args.selectors) and all(s in declared for s in args.selectors),
                'unknown or duplicate focused method selector')
        selected = sorted(args.selectors) if args.selectors else declared
        c.check(bool(selected), 'empty check selection')
        fixtures_before = support.fixtures(args.real_sample_manifest, args.git_fixture_request)
        production_before, checks_before = production_binding(), support.check_binding()
        support.RUN_ROOT = cli._output_path(args.scratch_root or ROOT / 'wp1_artifacts' / ('checks-run-' + uuid.uuid4().hex))
        support.RUN_ROOT.mkdir(parents=True, exist_ok=False)
        support.DETAILED = args.detailed
        # Import only modules selected by the exact allowlist above.
        classes = []
        for prefix in sorted({s.rsplit('.', 1)[0] for s in selected}):
            module, name = prefix.rsplit('.', 1)
            cls = getattr(importlib.import_module(module), name)
            classes.append(cls)
            if name == 'ParserGitChecks':
                cls.fixture_request = args.git_fixture_request
        suite = unittest.defaultTestLoader.loadTestsFromNames(selected)
        class Result(unittest.TextTestResult):
            def __init__(self, *a, **kw):
                super().__init__(*a, **kw)
                self.executed_ids = []
            def startTest(self, test):
                self.executed_ids.append(test.id())
                super().startTest(test)
        started = time.perf_counter_ns()
        result = unittest.TextTestRunner(verbosity=2, resultclass=Result).run(suite)
        elapsed = (time.perf_counter_ns() - started) // 1000
        production_after, checks_after = production_binding(), support.check_binding()
        fixtures_after = support.fixtures(args.real_sample_manifest, args.git_fixture_request)
        outside = sorted(n for n in sys.modules if n == 'test_real_input_common' or n.startswith('m2m_adapters'))
        drift = 'NONE' if (production_before, checks_before, fixtures_before) == (production_after, checks_after, fixtures_after) else 'DETECTED'
        observations = [row for cls in classes for row in getattr(cls, 'observations', [])]
        if not args.detailed and result.wasSuccessful():
            observations = [{k: v for k, v in row.items() if k in {'case', 'counts', 'reader_status', 'input_inventory', 'source_census', 'rows', 'per_outer_read_budget', 'forced_budget', 'limited_candidates_retained', 'revision_recovery'}} for row in observations]
        outcome = {'format': 'parser-check-execution-v1', 'runtime_and_validator': c.validator_identity(),
            'scope': 'PARSER_ONLY', 'lane': lane,
            'selection': 'FOCUSED' if args.selectors else 'FULL_LANE', 'selectors': args.selectors,
            'flags': vars(args) | {'scratch_root': str(support.RUN_ROOT)}, 'declared_ids': declared,
            'collected_ids': selected, 'executed_ids': result.executed_ids,
            'loaded_test_modules': sorted(n for n in sys.modules if n.startswith('test_')),
            'production_before': production_before, 'production_after': production_after,
            'checks_before': checks_before, 'checks_after': checks_after,
            'fixtures_before': fixtures_before, 'fixtures_after': fixtures_after, 'drift': drift,
            'tests_collected': len(selected), 'tests_run': result.testsRun,
            'failures': len(result.failures), 'errors': len(result.errors), 'skipped': len(result.skipped),
            'failure_details': [{'test': t.id(), 'traceback': message} for t, message in result.failures + result.errors],
            'skip_details': [{'test': t.id(), 'reason': reason} for t, reason in result.skipped],
            'successful': result.wasSuccessful() and drift == 'NONE' and not outside,
            'elapsed_microseconds': elapsed, 'outside_scope_modules_loaded': outside,
            'saved_source_check': 'COLLECTED' if any('.ParserSampleChecks.' in s or '.SampleIntakeChecks.' in s for s in selected) else 'NOT_COLLECTED',
            'source_observations': observations, 'packages': []}
        if args.detailed or not outcome['successful']:
            from m2m_python_parser.evidence import file_record
            outcome['packages'] = [{'path': str(p), 'files': [file_record(f) for f in sorted(p.iterdir())]}
                                   for cls in classes for p in getattr(cls, 'packages', [])]
        report = support.RUN_ROOT / 'check-results.json'
        with report.open('x', encoding='utf-8') as stream:
            json.dump(outcome, stream, indent=2)
        print(report)
        return 0 if outcome['successful'] else 1
    except (c.CoreError, OSError) as error:
        print(f'BLOCKED: {error}', file=sys.stderr)
        return 2


if __name__ == '__main__':
    raise SystemExit(main())
