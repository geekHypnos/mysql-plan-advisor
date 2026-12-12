#!/bin/sh
# Run on a trusted build, one SQL file per job. Preserve the CLI exit code.
set -eu
if [ "$#" -lt 1 ] || [ "$#" -gt 2 ]; then
    echo "usage: sh ci-audit.sh SQL_FILE [TRUSTED_BASELINE]" >&2
    exit 2
fi
sql=$1
if [ "$#" -eq 2 ]; then set -- --baseline "$2"; else set --; fi
if [ -n "${MPA_POLICY:-}" ]; then set -- "$@" --policy "$MPA_POLICY"; fi
exec java -jar "${MPA_JAR:-target/mysql-plan-advisor-0.1-SNAPSHOT.jar}" audit \
    --sql-file "$sql" --block "${MPA_BLOCK:-ALL}" --fail-unsupported "$@"
