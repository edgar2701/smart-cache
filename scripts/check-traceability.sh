#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Traceability checker (PLAN T-0.7; docs/plan/TRACEABILITY.md, rules 1 to 7).
# Reads PLAN.md, docs/plan/ACCEPTANCE-TESTS.md, docs/plan/TRACEABILITY.md and the
# sources (rule 6) and exits 0 when they agree, or 1 after printing each violation.
# Rule 8 (stubs) starts with T-R.1.
#
# Usage: scripts/check-traceability.sh [repository-root]

set -u

ROOT="${1:-$(cd "$(dirname "$0")/.." && pwd)}"

python3 -I - "$ROOT" <<'PY'
import os
import re
import sys

root = sys.argv[1]
errors = []


def read(rel):
    with open(os.path.join(root, rel), encoding="utf-8") as f:
        return f.read().split("\n")


def cells(line):
    return [c.strip() for c in line.split("|")]


def err(rule, msg):
    errors.append("regla %s: %s" % (rule, msg))


plan = read("PLAN.md")
acc = read("docs/plan/ACCEPTANCE-TESTS.md")
trace = read("docs/plan/TRACEABILITY.md")

TEST_ID = re.compile(r"^(AT|AD|CT|UT|IT)-[A-Za-z0-9][A-Za-z0-9-]*$")
SHORT = re.compile(r"^[A-Z]{1,4}\d+[a-z]?$")
TASK_ID = re.compile(r"^T-[0-9A-Za-z.]+$")
SPIKE_ID = re.compile(r"^S-\d+$")
RANGE = re.compile(r"…|\.\.\.")


REEXEC = re.compile(r"\([^()]*re-ejecut[^()]*\)")


def test_ids(text):
    """Test IDs named in a list, expanding short forms (C03 after AT-C02 is AT-C03).

    A parenthesised mention marked as a re-execution (AT-M03 re-ejecutada) names a
    test that another task owns, so it is not a claim of ownership and is dropped.
    """
    found = []
    family = None
    text = REEXEC.sub(" ", text)
    for token in re.split(r"[\s,;()]+", text):
        token = token.strip("`.:")
        if TEST_ID.match(token):
            found.append(token)
            family = token.split("-", 1)[0]
        elif family and SHORT.match(token):
            found.append(family + "-" + token)
    return found


# --- PLAN §11: task tables ("| ID | Tarea | Depende | Esf. | Pruebas |").
tasks = {}       # task id -> Depende cell
task_tests = {}  # task id -> Pruebas cell
in_table = False
for line in plan:
    if line.startswith("| ID | Tarea | Depende") or line.startswith("| ID | Pregunta y procedimiento | Depende"):
        in_table = True
        continue
    if not in_table:
        continue
    if not line.startswith("|"):
        in_table = False
        continue
    c = cells(line)
    if len(c) < 7 or c[1].startswith("-") or c[1] == "ID":
        continue
    if TASK_ID.match(c[1]) or SPIKE_ID.match(c[1]):
        tasks[c[1]] = c[3]
        task_tests[c[1]] = c[5]

# --- PLAN §10: requirements ("| REQ-nnn | ...").
reqs = set()
for line in plan:
    c = cells(line)
    if len(c) > 2 and re.match(r"^REQ-\d+$", c[1]):
        reqs.add(c[1])

# --- ACCEPTANCE-TESTS: one row per test, owner in column 5, REQ in column 9.
acc_tests = {}  # test id -> (owner, REQ cell)
acc_scope = {}  # test id -> (module, level), for rule 4
MODULE = re.compile(r"^(core|testkit|valkey|jackson2|jackson3|kotlinx|compression|opentelemetry|build-logic)\b")
ACC_ID = re.compile(r"^((?:AT|AD|CT|UT|IT)-[A-Za-z0-9][A-Za-z0-9-]*)")
for line in acc:
    c = cells(line)
    # A test row has at least five real cells; rows with four cells are cases of a
    # test (CT-L2-01 under CT-L2-IM) and are not counted. The ID is the leading token
    # (CT-L2-IM may carry a parenthesis), the owner is the task-shaped cell, and the
    # REQ is the last non-empty cell, whatever the table layout.
    if len(c) < 7 or not ACC_ID.match(c[1]):
        continue
    test_id = ACC_ID.match(c[1]).group(1)
    owners = [x for x in c[2:-2] if TASK_ID.match(x)]
    owner = owners[0] if owners else ""
    if test_id in acc_tests:
        err(2, "%s está definida dos veces en ACCEPTANCE-TESTS" % test_id)
    acc_tests[test_id] = (owner, c[-2])
    # Module and level sit right after each other: "core · test | U" or "testkit · test | C".
    for i in (2, 3):
        if i < len(c) and MODULE.match(c[i]) and i + 1 < len(c):
            acc_scope[test_id] = (c[i], c[i + 1])
            break

# --- Rule 2: one owner, present in PLAN §11, and listed only by that owner.
listed = {}  # test id -> task ids whose Pruebas cell names it
for task, pruebas in task_tests.items():
    for tid in test_ids(pruebas):
        listed.setdefault(tid, []).append(task)

for tid, (owner, _) in sorted(acc_tests.items()):
    if not owner or owner in ("—", "-"):
        err(2, "%s no tiene dueña en ACCEPTANCE-TESTS" % tid)
        continue
    if owner not in tasks:
        err(2, "%s tiene la dueña %s, que no existe en PLAN §11" % (tid, owner))
        continue
    owners_in_plan = listed.get(tid, [])
    if not owners_in_plan:
        err(2, "%s no aparece en la columna Pruebas de PLAN §11 (dueña %s)" % (tid, owner))
    elif len(owners_in_plan) > 1:
        err(2, "%s tiene dos dueñas en PLAN §11: %s" % (tid, ", ".join(sorted(owners_in_plan))))
    elif owners_in_plan[0] != owner:
        err(2, "%s: dueña %s en ACCEPTANCE-TESTS, pero PLAN §11 la lista en %s"
            % (tid, owner, owners_in_plan[0]))

for tid in sorted(listed):
    if tid not in acc_tests:
        err(2, "PLAN §11 lista %s (%s), que no existe en ACCEPTANCE-TESTS"
            % (tid, ", ".join(sorted(listed[tid]))))

# --- Rule 3: Depende names tasks or spikes; no cycles among tasks.
graph = {}
for task, depende in tasks.items():
    deps = []
    for token in re.split(r"[,;]", depende):
        token = token.strip()
        if token in ("", "—", "-"):
            continue
        if TASK_ID.match(token) or SPIKE_ID.match(token):
            deps.append(token)
        else:
            err(3, "Depende de %s contiene %r, que no es una tarea ni un spike" % (task, token))
    for d in deps:
        if d not in tasks:
            err(3, "Depende de %s apunta a %s, que no existe en PLAN §11" % (task, d))
    graph[task] = [d for d in deps if TASK_ID.match(d) and d in tasks]

state = {}  # node -> 1 while on the DFS path, 2 when finished


def visit(node, path):
    state[node] = 1
    for nxt in graph.get(node, []):
        if state.get(nxt) == 1:
            cycle = path[path.index(nxt):] + [nxt]
            err(3, "ciclo de dependencias: %s" % " -> ".join(cycle))
        elif nxt not in state:
            visit(nxt, path + [nxt])
    state[node] = 2


for task in sorted(graph):
    if task not in state:
        visit(task, [task])

# --- Rule 1: every REQ has at least one test in TRACEABILITY; ACCEPTANCE cites real REQs.
trace_tests = {}  # REQ id -> test cell in TRACEABILITY
for line in trace:
    c = cells(line)
    if len(c) > 3 and re.match(r"^REQ-\d+ ", c[1] + " "):
        trace_tests[c[1].split(" ")[0]] = c[2]

for req in sorted(reqs):
    if req not in trace_tests:
        err(1, "%s no tiene fila en TRACEABILITY" % req)
    elif trace_tests[req] in ("", "—", "-"):
        err(1, "%s no tiene pruebas en TRACEABILITY" % req)

for tid, (_, req_cell) in sorted(acc_tests.items()):
    for num in re.findall(r"\b\d{3}\b", req_cell):
        if "REQ-" + num not in reqs:
            err(1, "%s cita REQ-%s, que no existe en PLAN §10" % (tid, num))

# --- Rule 7: lists, not ranges, in test cells.
for task, pruebas in task_tests.items():
    if RANGE.search(pruebas):
        err(7, "rango en las pruebas de %s (usar lista)" % task)
for line in trace:
    c = cells(line)
    if len(c) > 3 and re.match(r"^REQ-\d+ ", c[1] + " ") and RANGE.search(c[2]):
        err(7, "rango en TRACEABILITY para %s" % c[1].split(" ")[0])

# --- Rule 4: core and testkit tests of level other than B and CR are written in red by exactly one
# T-R.2 task, and no other test is.
def core_like(tid):
    module, level = acc_scope.get(tid, ("", ""))
    return (module.startswith("core") or module.startswith("testkit")) and level not in ("B", "CR")


r2_tasks = {}  # test id -> T-R.2 task ids whose row names it
for line in plan:
    c = cells(line)
    if len(c) > 5 and re.match(r"^T-R\.2", c[1]):
        for tid in test_ids(line):
            r2_tasks.setdefault(tid, []).append(c[1])

for tid in sorted(acc_tests):
    if core_like(tid):
        n = len(r2_tasks.get(tid, []))
        if n != 1:
            err(4, "%s (%s, nivel %s) aparece %d veces en T-R.2*; debe aparecer una"
                % (tid, acc_scope[tid][0], acc_scope[tid][1], n))
for tid, names in sorted(r2_tasks.items()):
    if not core_like(tid):
        err(4, "%s está en %s, pero no es de core o testkit de nivel distinto de B y CR"
            % (tid, ", ".join(sorted(set(names)))))

# --- Rule 5: each invariant of PLAN §6.2 has its test row in ACCEPTANCE-TESTS.
inv_ids = []
in_62 = False
for line in plan:
    if line.startswith("### 6.2"):
        in_62 = True
        continue
    if in_62 and line.startswith("#") and not line.startswith("### 6.2"):
        break
    if in_62:
        inv_ids += re.findall(r"\*\*(INV-I\d+[a-z]?)\*\*", line)
acc_row_ids = set()
for line in acc:
    c = cells(line)
    if len(c) >= 3:
        m = re.match(r"^(INV-I\d+[a-z]?)\b", c[1])
        if m:
            acc_row_ids.add(m.group(1))
for inv in inv_ids:
    if inv not in acc_row_ids:
        err(5, "%s no tiene fila de prueba en ACCEPTANCE-TESTS" % inv)

# --- Rule 6: every @Tag in the code names a row of ACCEPTANCE-TESTS, and each test ID is tagged once per
# module and source set. The RED tag is not a test ID and is not checked here.
known_ids = set(acc_tests) | acc_row_ids
SKIP_DIRS = {".git", "build", ".gradle", ".codegraph", "node_modules"}
TAG = re.compile(r'@Tag\("([^"]+)"\)')
tagged = {}  # (scope, tag) -> count
for dirpath, dirnames, filenames in os.walk(root):
    dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
    for name in filenames:
        if not name.endswith((".kt", ".java")):
            continue
        path = os.path.join(dirpath, name)
        rel = os.path.relpath(path, root).replace(os.sep, "/")
        with open(path, encoding="utf-8", errors="replace") as f:
            text = f.read()
        parts = rel.split("/")
        if "src" in parts:
            i = parts.index("src")
            scope = ("/".join(parts[:i]), parts[i + 1] if i + 1 < len(parts) else "")
        else:
            scope = (rel, "")
        for m in TAG.finditer(text):
            tag = m.group(1)
            if tag == "RED":
                continue
            if tag not in known_ids:
                err(6, "@Tag(%s) en %s no tiene fila en ACCEPTANCE-TESTS" % (tag, rel))
            tagged[(scope, tag)] = tagged.get((scope, tag), 0) + 1
for (scope, tag), n in sorted(tagged.items()):
    if n > 1:
        err(6, "%s tiene %d @Tag en %s/%s; debe ser uno" % (tag, n, scope[0], scope[1]))

# --- Regla 8 (T-R.1): stubs. Cada TODO("<T-x.y>") del código nombra una tarea de PLAN §11 que aparece en la columna
# «Implementa» del Anexo A (PLAN §11.2). La parte de Depende frente a las pruebas se comprueba cuando existan las
# pruebas de T-R.2 (sus dueñas); hasta entonces esta regla comprueba solo la existencia y el Anexo.
ANNEX_TASK = re.compile(r"T-(?:R|\d+)\.\d+[a-z]?\d?")
annex_start = next(i for i, l in enumerate(plan) if l.startswith("### 11.2 Anexo A"))
annex_end = next(i for i, l in enumerate(plan) if i > annex_start and l.startswith("### "))
annex_impl = set()
for line in plan[annex_start:annex_end]:
    if line.startswith("|") and not line.startswith("| Símbolo"):
        c = cells(line)
        if len(c) >= 7:
            annex_impl.update(ANNEX_TASK.findall(c[-2]))
TODO_CALL = re.compile(r'TODO\("([^"]+)"\)')
for dirpath, dirnames, filenames in os.walk(root):
    dirnames[:] = [d for d in dirnames if d not in SKIP_DIRS]
    for name in filenames:
        if not name.endswith(".kt"):
            continue
        path = os.path.join(dirpath, name)
        rel = os.path.relpath(path, root).replace(os.sep, "/")
        if "/src/" not in "/" + rel:
            continue
        with open(path, encoding="utf-8", errors="replace") as f:
            for lineno, text in enumerate(f, 1):
                for m in TODO_CALL.finditer(text):
                    tid = m.group(1)
                    if not TASK_ID.match(tid):
                        err(8, "%s:%d TODO(%s) no nombra una tarea" % (rel, lineno, tid))
                    elif tid not in tasks:
                        err(8, "%s:%d TODO(%s) nombra una tarea que no está en PLAN §11" % (rel, lineno, tid))
                    elif tid not in annex_impl:
                        err(8, "%s:%d TODO(%s) no aparece en la columna «Implementa» del Anexo A" % (rel, lineno, tid))

if errors:
    for e in errors:
        print("ERROR " + e)
    print("%d errores" % len(errors))
    sys.exit(1)

print("0 errores: reglas 1 a 8 sobre PLAN.md, ACCEPTANCE-TESTS.md, TRACEABILITY.md y el código "
      "(%d tareas, %d pruebas, %d REQ)" % (len(tasks), len(acc_tests), len(reqs)))
PY
