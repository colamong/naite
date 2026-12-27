#!/usr/bin/env bash
# Checks that the commit is ready to be released as the given version. A version on Maven Central can never be changed,
# so this runs before anything is uploaded. Usage: check-release.sh 1.2.3
set -euo pipefail
version="$1"
cd "$(dirname "$0")/.."
problems=()

[[ "$version" =~ ^[0-9]+\.[0-9]+\.[0-9]+$ ]] || problems+=("'$version' is not a version like 1.2.3")

building="$(sed -n 's/^version=//p' gradle.properties)"
[ "$building" = "$version-SNAPSHOT" ] || problems+=("gradle.properties builds $building, not $version-SNAPSHOT")

grep -qE "^## ${version//./\\.} \([0-9]{4}-[0-9]{2}-[0-9]{2}\)$" CHANGELOG.md \
  || problems+=("CHANGELOG.md has no heading '## $version (YYYY-MM-DD)'")
[ -n "$(scripts/release-notes.sh "$version" | tr -d '[:space:]')" ] || problems+=("CHANGELOG.md says nothing about $version")

last="$(sed -nE 's/^## ([0-9]+\.[0-9]+\.[0-9]+) \([0-9-]+\)$/\1/p' CHANGELOG.md | grep -Fxv "$version" | head -1)"
baseline="$(sed -n 's/^apiBaseline=//p' gradle.properties)"
[ "$baseline" = "$last" ] || problems+=("the API is compared with $baseline (apiBaseline), not with the last release, $last")

for readme in README.md README.ko.md; do
  for wanted in "\"io.github.colamong:naite-spring-boot-starter:$version\"" " io.github.colamong:naite:$version" \
    "<version>$version</version>"; do
    grep -qF -- "$wanted" "$readme" || problems+=("$readme does not contain '$wanted'")
  done
  others="$(grep -oE "(naite[a-z-]*:|<version>)[0-9][^\"< ]*" "$readme" \
    | grep -vE "^(naite[a-z-]*:|<version>)${version//./\\.}$" | tr '\n' ' ' || true)"
  [ -z "$others" ] || problems+=("$readme installs another version: $others")
done

if [ ${#problems[@]} -gt 0 ]; then
  printf 'not ready: %s\n' "${problems[@]}" >&2
  exit 1
fi
echo "ready to release $version"
