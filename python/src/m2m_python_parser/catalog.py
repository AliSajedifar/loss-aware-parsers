"""Narrow recognition evidence, never an installed framework implementation.

Django 3.2 documented exports; Python 3.14 TYPE_CHECKING. Normal native
imports remain unresolved when their source provider has not been supplied.
"""
import ast

CATALOG = "django-3.2-static-v1"
TYPE_CATALOG = "python-3.14-typing-v1"
RELATION_APIS = {"django.db.models." + name: name for name in
                 ("ForeignKey", "OneToOneField", "ManyToManyField")}
ORDINARY_APIS = {"django.db.models." + name for name in
                ("CharField", "IntegerField", "BooleanField", "DateTimeField", "TextField")}
API_SYMBOLS = set(RELATION_APIS) | ORDINARY_APIS | {
    "django.db.models.Model", "django.apps.AppConfig", "typing.TYPE_CHECKING"}


def catalog_prefix(path):
    return any(api == path or api.startswith(path + ".") for api in API_SYMBOLS)


def classify_guards(native):
    """Classify only a proven sentinel or its simple negation; no evaluation."""
    for index in native.indices.values():
        def visit(node, guard="UNCONDITIONAL", purpose="RUNTIME"):
            if index.guards.get(node) != (guard, purpose):
                native.invalidate_reads()
            index.guards[node] = (guard, purpose)
            if isinstance(node, ast.If):
                test = node.test
                negated = isinstance(test, ast.UnaryOp) and isinstance(test.op, ast.Not)
                value = test.operand if negated else test
                api, provenance = native.api(value, index.at[node])
                sentinel = api == "typing.TYPE_CHECKING" and provenance.purposes <= {"RUNTIME"}
                compound = not sentinel and any(native.api(n, index.at[node])[0] == "typing.TYPE_CHECKING"
                    for n in ast.walk(test) if isinstance(n, (ast.Name, ast.Attribute)))
                visit(test, guard, purpose)
                for truth, body in ((True, node.body), (False, node.orelse)):
                    branch_guard, branch_purpose = guard, purpose
                    if purpose == "RUNTIME":
                        if sentinel:
                            type_only = truth != negated
                            branch_guard = "TYPE_CHECKING" if type_only else "RUNTIME_BRANCH"
                            branch_purpose = "TYPE_ONLY" if type_only else "RUNTIME"
                        elif compound:
                            branch_guard, branch_purpose = "TYPE_CONDITION_UNKNOWN", "UNKNOWN"
                            native.limits.add(index.source.record["path"] + ":COMPOUND_TYPE_CONDITION")
                        else:
                            branch_guard = "CONDITIONAL"
                    for statement in body:
                        visit(statement, branch_guard, branch_purpose)
                return
            for child in ast.iter_child_nodes(node):
                visit(child, guard, purpose)
        visit(index.source.tree)
