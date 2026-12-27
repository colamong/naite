#!/usr/bin/env bash
# Adds a version to the Maven repository on the gh-pages branch and creates the GitHub release for its tag.
# Meant for .github/workflows/release.yml. Running it again finishes what an earlier run left undone.
set -euo pipefail
version="$1"
root="$(cd "$(dirname "$0")/.." && pwd)"
pages="$root/build/gh-pages"
cd "$root"

git config user.name "github-actions[bot]"
git config user.email "41898282+github-actions[bot]@users.noreply.github.com"
if git ls-remote --exit-code origin refs/heads/gh-pages >/dev/null; then
  git fetch origin gh-pages
  git worktree add "$pages" -B gh-pages origin/gh-pages
else
  git worktree add --orphan -B gh-pages "$pages"
  touch "$pages/.nojekyll"
fi

released="$pages/maven/io/github/colamong"
if [ -e "$released/naite/$version" ]; then
  echo "version $version is already in the Maven repository; released versions never change"
  # What was attested now has to be what was released then.
  ./gradlew jar -Pversion="$version"
  for module in naite naite-spring-boot-starter; do
    cmp "$module/build/libs/$module-$version.jar" "$released/$module/$version/$module-$version.jar"
  done
else
  # Gradle merges the version into the metadata that is already there.
  ./gradlew publishAllPublicationsToBuildRepository -Pversion="$version" -PrepositoryDirectory="$pages/maven"
  git -C "$pages" add -A
  git -C "$pages" commit -m "naite $version"
  git -C "$pages" push origin gh-pages
fi

notes="$(scripts/release-notes.sh "$version")"
if ! gh release list --limit 1000 --json tagName --jq '.[].tagName' | grep -Fxq "v$version"; then
  gh release create "v$version" --verify-tag --title "naite $version" --notes "$notes"
fi
gh release upload "v$version" --clobber \
  "$released/naite/$version/naite-$version.jar" \
  "$released/naite-spring-boot-starter/$version/naite-spring-boot-starter-$version.jar"
