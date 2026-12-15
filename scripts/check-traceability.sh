#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Traceability checker (PLAN T-0.7; docs/plan/TRACEABILITY.md, rules 1, 2, 3 and 7).
# Reads PLAN.md, docs/plan/ACCEPTANCE-TESTS.md and docs/plan/TRACEABILITY.md and
# exits 0 when they agree, or 1 after printing each violation. Rules 4, 5 and 6
# are not implemented yet; rule 8 starts with T-R.1.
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

if errors:
    for e in errors:
        print("ERROR " + e)
    print("%d errores" % len(errors))
    sys.exit(1)

print("0 errores: reglas 1, 2, 3 y 7 sobre PLAN.md, ACCEPTANCE-TESTS.md y TRACEABILITY.md "
      "(%d tareas, %d pruebas, %d REQ)" % (len(tasks), len(acc_tests), len(reqs)))
PY
