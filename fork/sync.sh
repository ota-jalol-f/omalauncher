#!/usr/bin/env bash
set -euo pipefail

REPO=avalv/omalauncher
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-25-openjdk-amd64}"
export PATH="$JAVA_HOME/bin:$PATH"

echo "== $(date -Is) sync"

issue() {
  local title=$1 body=$2
  if gh issue list -R "$REPO" --state open --search "\"$title\" in:title" --json number --jq '.[0].number' | grep -q .; then return; fi
  gh issue create -R "$REPO" --title "$title" --body "$body" >/dev/null
}

[ "$(git branch --show-current)" = avalv ] || { echo "not on avalv; skipped"; exit 0; }
[ -z "$(git status --porcelain)" ] || { echo "uncommitted changes; skipped"; exit 0; }

git fetch -q upstream --tags
latest=$(git tag -l 'v*' --sort=-v:refname | grep -E '^v[0-9]+\.[0-9]+\.[0-9]+$' | head -1 || true)
[ -n "$latest" ] || { echo "no upstream vX.Y.Z tag; skipped"; exit 0; }
version=${latest#v}
released() { git ls-remote --tags origin "refs/tags/$version-avalv.*" | grep -q .; }
if git merge-base --is-ancestor "$latest" HEAD && released; then
  echo "up to date with $latest"
  exit 0
fi
echo "upstream released $version"

before=$(git rev-parse HEAD)
failed_step() {
  local line=$1
  git merge --abort 2>/dev/null || true
  git checkout -q -f avalv
  git reset -q --hard "$before"
  issue "Sync: $latest stopped at sync.sh line $line" "Syncing upstream $latest failed at \`fork/sync.sh\` line $line. \`avalv\` was put back where it was; see the server's sync log."
  echo "failed at line $line; avalv restored, issue opened"
}
trap 'failed_step $LINENO' ERR

git checkout -q main
git merge -q --ff-only upstream/main
git checkout -q avalv
if git merge-base --is-ancestor "$latest" HEAD; then
  echo "$latest already merged, not released yet"
elif ! git merge -q --no-edit -m "Merge upstream $latest into avalv" "$latest"; then
  conflicts=$(git diff --name-only --diff-filter=U | sed 's/^/- /')
  git merge --abort
  trap - ERR
  issue "Sync: $latest conflicts with the fork" "Upstream $latest doesn't merge into \`avalv\` cleanly. Files:

$conflicts

Nothing was released; Omalauncher A stays on its current version until this is resolved."
  echo "conflict; issue opened"
  exit 1
fi

changed() { ! git diff --quiet "$before" HEAD -- "$@"; }
changed scripts/fetch-proot.sh patches/proot && scripts/fetch-proot.sh
changed scripts/fetch-burrow.sh patches/burrow scripts/fetch-proot.sh && scripts/fetch-burrow.sh
changed scripts/fetch-ghostty-vt.sh && scripts/fetch-ghostty-vt.sh
changed scripts/fetch-sherpa.sh && JAVA_HOME=/usr/lib/jvm/java-17-openjdk-amd64 scripts/fetch-sherpa.sh

notes=$(awk -v v="$version" '$0 ~ "^## "v" " {on=1; next} on && /^## / {exit} on' CHANGELOG.md)
trap - ERR
if fork/release.sh 1 "Автоматическое обновление до версии автора $version с нашими доработками.

Что нового у автора:
$notes"; then
  git push -q origin main
  echo "released $version-avalv.1"
  exit 0
fi
if [ "$(git ls-remote origin refs/heads/avalv | cut -f1)" = "$(git rev-parse HEAD)" ]; then
  issue "Sync: $latest is merged but not released" "Upstream $latest was merged into \`avalv\` and pushed, but \`fork/release.sh\` didn't publish the release; see the server's sync log."
  echo "merged and pushed, release failed; issue opened"
else
  git reset -q --hard "$before"
  issue "Sync: $latest doesn't build or pass the fork's check" "After merging upstream $latest into \`avalv\`, \`fork/check.sh\` or the release build failed; see the server's sync log. The merge was undone; nothing was released."
  echo "check or build failed; merge undone, issue opened"
fi
exit 1
