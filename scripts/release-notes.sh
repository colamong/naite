#!/usr/bin/env bash
# Prints what CHANGELOG.md says about a version. Usage: release-notes.sh 1.2.3
set -euo pipefail
awk -v version="$1" '/^## /{found = ($2 == version)} found && !/^## /' "$(dirname "$0")/../CHANGELOG.md"
