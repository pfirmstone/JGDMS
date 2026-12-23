#!/bin/bash
#
# check-constraint-maps.sh
#
# Fails when a constrainable proxy calls a server method that none of its
# client-to-server method maps names: that call leaves the client with no client
# constraints, while the proxy still reports them. See ConstraintMapCheck in
# tools/serial-schema-tracker for what counts as a proxy and as a call.
#
# Run AFTER a full build: it scans every module's target/classes. A module that
# was not built is not checked; with no proxy built at all the check fails.
#
# Exit 0 = clean (or tool not built); exit 1 = unmapped call, or nothing to check.

set -u
ROOT="$(cd "$(dirname "$0")" && pwd)"
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
TOOL="$ROOT/tools/serial-schema-tracker/target/classes"

if [ ! -d "$TOOL" ]; then
    echo "serial-schema-tracker not built; run 'mvn -pl :serial-schema-tracker compile' first. Skipping." >&2
    exit 0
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
# Core asm only, highest version (see check-serial-schema.sh).
for j in $(find "$HOME/.m2/repository/org/ow2/asm/asm" -maxdepth 2 -name 'asm-[0-9]*.jar' ! -name '*-sources*' ! -name '*-javadoc*' 2>/dev/null | sort -V | tail -1); do CP="$CP:$j"; done

exec "$JAVA" -cp "$CP" org.apache.river.tool.serial.ConstraintMapCheck "${SCAN[@]}"
