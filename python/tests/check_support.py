"""Explicit test lanes, local scratch and execution-bound release gates."""
import ast
import uuid
from pathlib import Path

from m2m_python_parser import common as c
from m2m_python_parser.evidence import ROOT, binding, file_record, production_binding

CLASSES = {
    'test_wp1_core': ('CoreChecks',), 'test_wp2_native': ('NativeChecks',),
    'test_wp3_integrated': ('IntegratedChecks',), 'test_review_fixes': ('ReviewFixChecks',),
    'test_parser_delivery': ('ParserGitChecks', 'SnapshotChecks'),
    'test_efficiency': ('EfficiencyChecks',),
    'test_source_view': ('SourceViewChecks',),
    'test_onboarding': ('OnboardingChecks',),
}
RUN_ROOT = None
DETAILED = False


def declared_ids(lane):
    c.check(lane == 'parser-default', 'public source includes parser-default only; research release lane is unavailable')
    selected = {m: list(names) for m, names in CLASSES.items()}
    result = []
    # Read declarations as inert source before importing any selected test module.
    for module, classes in selected.items():
        tree = ast.parse((ROOT / 'tests' / (module + '.py')).read_bytes())
        for cls in tree.body:
            if isinstance(cls, ast.ClassDef) and cls.name in classes:
                result.extend(f'{module}.{cls.name}.{m.name}' for m in cls.body
                              if isinstance(m, ast.FunctionDef) and m.name.startswith('test_'))
    return sorted(result)


def check_binding():
    names = [f'tests/{m}.py' for m in CLASSES]
    names += ['run_wp1_checks.py', 'scripts/run_wp1_checks.py', 'tests/check_support.py',
              'tests/archive_support.py', 'tests/parser_input_checks.py',
              'tests/real_input_support.py', 'scripts/efficiency_probe.py']
    paths = [ROOT / n for n in names] + sorted((ROOT / 'tests/fixtures').glob('wp*_sources.json'))
    return binding([file_record(p, relative_to=ROOT) for p in sorted(paths)])


def delivery_binding():
    # Public documentation/configuration metadata, separate from executable checks.
    names = ['README.md', 'docs/DEVELOPMENT.md', 'docs/usage/USAGE.md',
             'docs/usage/EFFICIENCY_TOOLS_EN.md', 'examples/small_project/README.md',
             'examples/small_project/provider-context.json']
    return binding([file_record(ROOT / name, relative_to=ROOT) for name in names])


def fixtures(sample=None, git=None):
    rows = {p.name: file_record(p) for p in sorted((ROOT / 'tests/fixtures').glob('wp*_sources.json'))}
    c.check(sample is None, 'saved-source campaign is not included in the public source')
    if git:
        rows['git_fixture_request'] = file_record(git)
    return rows


def artifact_directory(label):
    global RUN_ROOT
    if RUN_ROOT is None:
        RUN_ROOT = ROOT / 'wp1_artifacts' / ('checks-' + uuid.uuid4().hex)
        RUN_ROOT.mkdir(parents=True, exist_ok=False)
    path = RUN_ROOT / label
    path.mkdir(exist_ok=False)
    return path


def require_gate(result, *, lane, required_fixtures, production=None, checks=None):
    production = production if production is not None else production_binding()
    checks = checks if checks is not None else check_binding()
    ids = declared_ids(lane)
    c.check(result.get('format') == 'parser-check-execution-v1' and result.get('scope') == 'PARSER_ONLY' and
            result.get('lane') == lane and result.get('selection') == 'FULL_LANE', 'focused/wrong-lane result is not a full gate')
    c.check(result.get('declared_ids') == result.get('collected_ids') == ids and
            sorted(result.get('executed_ids', [])) == ids, 'declared test-ID coverage mismatch')
    c.check(result.get('production_before') == result.get('production_after') == production and
            result.get('checks_before') == result.get('checks_after') == checks and
            result.get('drift') == 'NONE', 'stale suite or execution source drift')
    c.check(result.get('fixtures_before') == result.get('fixtures_after') == required_fixtures and
            (lane != 'parser-release' or 'saved_source_manifest' in required_fixtures), 'required fixture identity mismatch')
    c.check(result.get('successful') is True and all(result.get(k) == 0 for k in ('failures', 'errors', 'skipped')) and
            result.get('outside_scope_modules_loaded') == [], 'failed/incomplete/outside-scope suite')
    return 'PASS'


IMPACT = {
    'prose': ['metadata_transport'], 'tests': ['affected_checks', 'runner_controls'],
    'validator': ['guard_checks', 'revalidate_saved_bytes'],
    'writer': ['publication_boundary_checks', 'necessary_stored_content_only'],
    'native': ['semantic_witnesses', 'final_suite', 'affected_production_repeatability'],
    'unknown': ['resolve_semantic_impact_before_production'],
}


def impact_actions(kind):
    c.check(kind in IMPACT, 'unknown change-impact category')
    return list(IMPACT[kind])

PACKAGE_GRAPH = {("app.py", "pkg/__init__.py", "IMPORTS"): 5,
    ("pkg/__init__.py", "pkg/impl.py", "IMPORTS"): 3,
    ("pkg/__init__.py", "pkg/cycle.py", "IMPORTS"): 1,
    ("pkg/impl.py", "pkg/cycle.py", "IMPORTS"): 1,
    ("pkg/cycle.py", "pkg/impl.py", "IMPORTS"): 1,
    ("app.py", "pkg/impl.py", "INVOKES_DECLARED"): 2,
    ("app.py", "pkg/impl.py", "EXTENDS"): 2}
