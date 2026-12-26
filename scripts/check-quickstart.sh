#!/usr/bin/env bash
# Criterion 14: an empty Spring Boot project saves, compares and restores with one dependency, at most ten lines
# and no SQL. Usage: check-quickstart.sh [Spring Boot version] [repository URL] [naite version]
set -euo pipefail
root="$(cd "$(dirname "$0")/.." && pwd)"
boot="${1:-4.2.1}"
repository="${2:-$root/build/repository}"
version="${3:-$(sed -n 's/^version=//p' "$root/gradle.properties")}"
source="$root/quickstart/src/main/java/quickstart/Quickstart.java"

if [ $# -lt 2 ]; then
  "$root/gradlew" -p "$root" -q publishAllPublicationsToBuildRepository
fi

lines="$(sed -n '/naite:start/,/naite:end/p' "$source" | grep -v 'naite:' | grep -c '[^[:space:]]')"
dependencies="$(grep -c 'io.github.colamong:' "$root/quickstart/build.gradle.kts")"
sql="$(find "$root/quickstart/src" -name '*.sql' | wc -l | tr -d ' ')"
echo "lines: $lines, dependencies: $dependencies, SQL files: $sql"
[ "$lines" -le 10 ] && [ "$dependencies" -eq 1 ] && [ "$sql" -eq 0 ]

"$root/gradlew" -p "$root/quickstart" -q --refresh-dependencies \
  -PspringBoot="$boot" -PnaiteRepository="$repository" -PnaiteVersion="$version" bootRun
echo "quickstart works with Spring Boot $boot"
