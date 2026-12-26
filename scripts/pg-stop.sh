#!/usr/bin/env bash
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
bin="${NAITE_PG_BIN:-$(brew --prefix)/opt/postgresql@19/bin}"
"$bin/pg_ctl" -D "$root/build/pg" -m fast -w stop
