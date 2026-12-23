#!/bin/bash
#
# check-constraint-maps.sh
#
# Fails when a constrainable proxy calls a server method that none of its
# client-to-server method maps names, or, for a proxy with no map, a method it
# does not expose: that call leaves the client with no client constraints, while
# the proxy still reports them. See ConstraintMapCheck in
# tools/serial-schema-tracker for what counts as a proxy and as a call.
#
# Run AFTER a full build: it scans every module's target/classes, and fails when
# a proxy named in constraint-maps.golden is not seen.
#
# After adding, removing or renaming a proxy, build every module and run
#
#     ./check-constraint-maps.sh --regenerate
#
# then commit constraint-maps.golden.
#
# Exit 0 = clean; anything else = a finding, a missing proxy, or nothing checked.

set -u
ROOT="$(cd "$(dirname "$0")" && pwd)"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
TOOL="$ROOT/tools/serial-schema-tracker/target/classes"

if [ ! -d "$TOOL" ]; then
    echo "FAIL: serial-schema-tracker not built, so nothing was checked; run 'mvn -pl :serial-schema-tracker compile' first." >&2
    exit 1
fi

CP="$TOOL"
SCAN=()
for d in $(find "$ROOT" -type d -path '*/target/classes' | sort); do
    CP="$CP:$d"
    case "$d" in
        "$ROOT"/services/*|"$ROOT"/jgdms-lib-dl/*|"$ROOT"/phoenix-activation/*)
            SCAN+=(--scan "$d") ;;
    esac
done

# Core asm only, highest version, looked for where check-serial-schema.sh looks
# and in its order: the built dist/lib, then the local Maven repository. That is
# maven.repo.local where one is set (MAVEN_REPO_LOCAL from the pom, else
# MAVEN_ARGS or MAVEN_OPTS), then ~/.m2.
highest_asm() {
    find "$@" -name 'asm-[0-9]*.jar' ! -name '*-sources*' ! -name '*-javadoc*' 2>/dev/null \
        | sort -V | tail -1
}
REPO="${MAVEN_REPO_LOCAL:-}"
if [ -z "$REPO" ]; then
    for a in ${MAVEN_ARGS:-} ${MAVEN_OPTS:-}; do
        case "$a" in -Dmaven.repo.local=*) REPO="${a#-Dmaven.repo.local=}" ;; esac
    done
fi
# A drive letter's colon would split the class path below.
if [ -n "$REPO" ] && command -v cygpath >/dev/null 2>&1; then
    REPO="$(cygpath -u "$REPO")"
fi
ASM="$(highest_asm "$ROOT/dist/target" -path '*/lib/*')"
if [ -z "$ASM" ] && [ -n "$REPO" ]; then
    ASM="$(highest_asm "$REPO/org/ow2/asm/asm" -maxdepth 2)"
fi
if [ -z "$ASM" ]; then
    ASM="$(highest_asm "$HOME/.m2/repository/org/ow2/asm/asm" -maxdepth 2)"
fi
if [ -z "$ASM" ]; then
    echo "FAIL: no asm jar in dist/target or in the local Maven repository, so nothing was checked." >&2
    exit 1
fi
CP="$CP:$ASM"

exec "$JAVA" -cp "$CP" org.apache.river.tool.serial.ConstraintMapCheck \
    --expect "$ROOT/constraint-maps.golden" "$@" "${SCAN[@]}"
