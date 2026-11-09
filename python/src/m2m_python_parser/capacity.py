"""One explicit bounded capacity contract for intake, analysis and readback."""
from dataclasses import asdict, dataclass


@dataclass(frozen=True)
class Capacity:
    files: int = 10000
    source_bytes: int = 134217728
    file_bytes: int = 8388608
    request_bytes: int = 16777216
    tree_bytes: int = 33554432
    tree_entries: int = 200000
    package_bytes: int = 536870912
    git_batch_objects: int = 256
    git_timeout_seconds: int = 60
    solver_iterations: int = 256
    export_names: int = 65536

    def record(self):
        return asdict(self)


def capacity(value=None):
    if isinstance(value, Capacity):
        value = value.record()
    if value is None:
        return Capacity()
    ceilings = Capacity().record()
    if (type(value) is not dict or set(value) != set(ceilings) or
            any(type(v) is not int or not 0 < v <= ceilings[k] for k, v in value.items())):
        # Local import avoids a common/capacity import cycle.
        from .common import CoreError
        raise CoreError("invalid explicit capacity or capacity exceeds implementation ceiling")
    return Capacity(**value)
