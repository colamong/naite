#!/usr/bin/env bash
# 시험·벤치마크용 PostgreSQL을 build/pg에 만들고 127.0.0.1:55432에서 띄운다.
set -euo pipefail
export LC_ALL=en_US.UTF-8 # macOS에서 없으면 postmaster가 뜨지 않는다
unset MallocSpaceEfficient MallocNanoZone # 일부 macOS 앱이 물려주며, 메모리 할당을 느리게 해 측정을 망친다
root="$(cd "$(dirname "$0")/.." && pwd)"
bin="${NAITE_PG_BIN:-$(brew --prefix)/opt/postgresql@19/bin}"
data="$root/build/pg"
if [ ! -f "$data/PG_VERSION" ]; then
  mkdir -p "$root/build"
  "$bin/initdb" -D "$data" -U naite --auth=trust -E UTF-8 --locale=C >/dev/null
  cat >> "$data/postgresql.conf" <<'CONF'
listen_addresses = '127.0.0.1'
port = 55432
unix_socket_directories = ''
shared_buffers = '4GB'
max_connections = 100
CONF
fi
"$bin/pg_ctl" -D "$data" status >/dev/null 2>&1 || "$bin/pg_ctl" -D "$data" -l "$root/build/pg.log" -w start >/dev/null
"$bin/psql" -h 127.0.0.1 -p 55432 -U naite -d postgres -Atqc "select 1 from pg_database where datname='naite'" | grep -q 1 \
  || "$bin/createdb" -h 127.0.0.1 -p 55432 -U naite naite
echo "export NAITE_TEST_JDBC_URL=jdbc:postgresql://127.0.0.1:55432/naite NAITE_TEST_JDBC_USER=naite NAITE_TEST_JDBC_PASSWORD="
