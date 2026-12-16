#!/usr/bin/env bash
# SPDX-License-Identifier: Apache-2.0
#
# Tests scripts/check-traceability.sh (UT-RED-TAG, nivel B; PLAN T-0.7, rules
# 1, 2, 3, 7 and 8 of docs/plan/TRACEABILITY.md). The checker must pass on the
# repository and must fail on each negative fixture. Fixtures are copies of the
# plan documents, mutated at run time in a temporary directory and never versioned.
#
# Usage: scripts/test/test-check-traceability.sh

set -u

HERE="$(cd "$(dirname "$0")" && pwd)"
REPO="$(cd "$HERE/../.." && pwd)"
CHECK="$REPO/scripts/check-traceability.sh"
WORK="$(mktemp -d)"
trap 'rm -rf "$WORK"' EXIT

total=0
failed=0

report() { # name result
  total=$((total + 1))
  if [ "$2" = "OK" ]; then
    echo "OK     $1"
  else
    echo "FALLO  $1"
    failed=$((failed + 1))
  fi
}

# Mutation helper, written once into the work directory. It locates exactly one
# row by its prefix and changes one cell, appends text to the last cell, or
# replaces a text inside the row. It fails if the row is not unique.
cat > "$WORK/mutate.py" <<'PY'
import sys
root, rel, op = sys.argv[1], sys.argv[2], sys.argv[3]
path = root + "/" + rel
lines = open(path, encoding="utf-8").read().split("\n")

def find(prefix):
    hits = [i for i, l in enumerate(lines) if l.startswith(prefix)]
    if len(hits) != 1:
        sys.exit("fixture: expected one row starting with %r, found %d" % (prefix, len(hits)))
    return hits[0]

if op == "set-cell":            # prefix index value
    i = find(sys.argv[4])
    parts = lines[i].split("|")
    parts[int(sys.argv[5])] = " " + sys.argv[6] + " "
    lines[i] = "|".join(parts)
elif op == "append-cell":       # prefix text
    i = find(sys.argv[4])
    lines[i] = lines[i].rstrip()[:-1].rstrip() + ", " + sys.argv[5] + " |"
elif op == "replace":           # prefix old new
    i = find(sys.argv[4])
    if sys.argv[5] not in lines[i]:
        sys.exit("fixture: text not found in row: " + sys.argv[5])
    lines[i] = lines[i].replace(sys.argv[5], sys.argv[6], 1)
else:
    sys.exit("fixture: unknown op " + op)
open(path, "w", encoding="utf-8").write("\n".join(lines))
PY

# Copies the plan documents into a fresh fixture root (same layout as the repo).
make_fixture() { # name -> prints fixture root
  local dir="$WORK/$1"
  mkdir -p "$dir/docs/plan"
  cp "$REPO/PLAN.md" "$dir/PLAN.md"
  cp "$REPO/docs/plan/ACCEPTANCE-TESTS.md" "$REPO/docs/plan/TRACEABILITY.md" "$dir/docs/plan/"
  printf '%s\n' "$dir"
}

mutate() { # root relative-file op args...
  local root="$1" rel="$2"
  shift 2
  python3 -I "$WORK/mutate.py" "$root" "$rel" "$@" || {
    echo "    fixture construction failed"
    return 1
  }
}

# Expects the checker to pass on the given root.
expect_ok() { # name root
  if bash "$CHECK" "$2" >"$WORK/out.txt" 2>&1; then
    report "$1" OK
  else
    report "$1" FAIL
    sed 's/^/    /' "$WORK/out.txt" | head -20
  fi
}

# Expects the checker to fail on the given root and to print the expected text.
expect_fail() { # name root expected-text
  if bash "$CHECK" "$2" >"$WORK/out.txt" 2>&1; then
    report "$1" FAIL
    echo "    the checker passed on a negative fixture"
  elif grep -q -F -- "$3" "$WORK/out.txt"; then
    report "$1" OK
  else
    report "$1" FAIL
    echo "    expected text not found: $3"
    sed 's/^/    /' "$WORK/out.txt" | head -10
  fi
}

# --- Positive: the real plan documents pass with exit 0.
expect_ok UT-RED-TAG_plan_documents_pass "$REPO"

# --- Rule 1: a REQ without any test (TRACEABILITY, test column of REQ-005).
root=$(make_fixture req_sin_prueba)
mutate "$root" docs/plan/TRACEABILITY.md set-cell "| REQ-005 " 2 "—" || exit 1
expect_fail UT-RED-TAG_neg_req_sin_prueba "$root" "REQ-005"

# --- Rule 2: a test listed under a second owner (AT-M02 added to the T-0.8b row).
root=$(make_fixture prueba_con_dos_duenas)
mutate "$root" PLAN.md append-cell "| T-0.8b |" "AT-M02" || exit 1
expect_fail UT-RED-TAG_neg_dos_duenas "$root" "AT-M02"

# --- Rule 2: a test without an owner (empty Dueña cell of AT-M03).
root=$(make_fixture prueba_sin_dueña)
mutate "$root" docs/plan/ACCEPTANCE-TESTS.md set-cell "| AT-M03 " 5 "" || exit 1
expect_fail UT-RED-TAG_neg_prueba_sin_dueña "$root" "AT-M03"

# --- Rule 2: an owner that does not exist in PLAN §11 (T-9.99).
root=$(make_fixture dueña_inexistente)
mutate "$root" docs/plan/ACCEPTANCE-TESTS.md set-cell "| AT-M03 " 5 "T-9.99" || exit 1
expect_fail UT-RED-TAG_neg_dueña_inexistente "$root" "T-9.99"

# --- Rule 3: a Depende value that is not a task or spike ID (an ADR).
root=$(make_fixture depende_adr)
mutate "$root" PLAN.md set-cell "| T-0.9 " 3 "ADR-010" || exit 1
expect_fail UT-RED-TAG_neg_depende_adr "$root" "ADR-010"

# --- Rule 3: a dependency cycle (T-0.4 depends on itself).
root=$(make_fixture ciclo)
mutate "$root" PLAN.md set-cell "| T-0.4 " 3 "T-0.4" || exit 1
expect_fail UT-RED-TAG_neg_ciclo "$root" "ciclo"

# --- Rule 7: a range instead of a list (M11…M16 in the T-0.8a row).
root=$(make_fixture rango)
mutate "$root" PLAN.md replace "| T-0.8a " "M11, M16" "M11…M16" || exit 1
expect_fail UT-RED-TAG_neg_rango "$root" "rango"

# --- Rule 2: a PLAN §11 test ID that does not exist in ACCEPTANCE-TESTS.
root=$(make_fixture id_fantasma)
mutate "$root" PLAN.md append-cell "| T-10.4 " "AT-ZZ99" || exit 1
expect_fail UT-RED-TAG_neg_id_fantasma "$root" "AT-ZZ99"

echo
# --- Rule 4: a core test that no T-R.2 task writes in red (AT-K01 removed from T-R.2c1).
root=$(make_fixture rule4_prueba_core_sin_r2)
mutate "$root" PLAN.md replace "| T-R.2c1 " "AT-K01, " "" || exit 1
expect_fail UT-RED-TAG_neg_r2_falta_prueba "$root" "regla 4: AT-K01"

# --- Rule 4: a core test written twice under T-R.2 (AT-K03 added to T-R.2a).
root=$(make_fixture rule4_prueba_core_doble)
mutate "$root" PLAN.md append-cell "| T-R.2a " "AT-K03" || exit 1
expect_fail UT-RED-TAG_neg_r2_prueba_doble "$root" "regla 4: AT-K03"

# --- Rule 5: an invariant of PLAN §6.2 without its test row (INV-I7 renamed in ACCEPTANCE-TESTS).
root=$(make_fixture rule5_invariante_sin_prueba)
mutate "$root" docs/plan/ACCEPTANCE-TESTS.md replace "| INV-I7 " "INV-I7" "XNV-I7" || exit 1
expect_fail UT-RED-TAG_neg_invariante_sin_prueba "$root" "INV-I7"

# --- Rule 6: the same test ID tagged twice in one module and source set.
root=$(make_fixture rule6_tag_duplicado)
mkdir -p "$root/build-logic/src/test/kotlin/x"
printf '@Tag("AT-M06")\nclass A\n' > "$root/build-logic/src/test/kotlin/x/A.kt"
printf '@Tag("AT-M06")\nclass B\n' > "$root/build-logic/src/test/kotlin/x/B.kt"
expect_fail UT-RED-TAG_neg_tag_duplicado "$root" "AT-M06"

# --- Rule 6: a code tag with no row in ACCEPTANCE-TESTS.
root=$(make_fixture rule6_tag_sin_fila)
mkdir -p "$root/build-logic/src/test/kotlin/x"
printf '@Tag("AT-ZZ77")\nclass C\n' > "$root/build-logic/src/test/kotlin/x/C.kt"
expect_fail UT-RED-TAG_neg_tag_sin_fila "$root" "AT-ZZ77"

# --- Rule 8: a stub that names a task that does not exist in PLAN §11 (T-9.99).
root=$(make_fixture rule8_tarea_inexistente)
mkdir -p "$root/smart-cache-core/src/main/kotlin/x"
printf 'fun f(): Unit = TODO("T-9.99")\n' > "$root/smart-cache-core/src/main/kotlin/x/F.kt"
expect_fail UT-RED-TAG_neg_stub_tarea_inexistente "$root" "T-9.99"

# --- Rule 8: a stub whose task exists in PLAN §11 but is not in the Annex A «Implementa» column (T-11.4).
root=$(make_fixture rule8_tarea_fuera_del_anexo)
mkdir -p "$root/smart-cache-core/src/main/kotlin/x"
printf 'fun f(): Unit = TODO("T-11.4")\n' > "$root/smart-cache-core/src/main/kotlin/x/F.kt"
expect_fail UT-RED-TAG_neg_stub_fuera_del_anexo "$root" "T-11.4"

echo "total=$total failed=$failed"
[ "$failed" -eq 0 ]
