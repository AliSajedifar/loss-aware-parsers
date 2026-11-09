from pathlib import Path
import sys

a, b = map(Path, sys.argv[1:])
for phase, names in [('facts', ['input.json', 'facts.ndjson', 'complete.json']), ('native', ['input.json', 'native.json', 'validation.json', 'complete.json'])]:
    for name in names:
        assert (a/phase/name).read_bytes() == (b/phase/name).read_bytes(), (phase, name)
        print('PASS deterministic scientific bytes:', phase, name)
