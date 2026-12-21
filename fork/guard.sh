#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
BASE=$(git merge-base HEAD upstream/main 2>/dev/null) || { echo "guard: no upstream/main; run git fetch upstream" >&2; exit 1; }
mapfile -t changed < <(git diff --name-only "$BASE")
bad=()
for f in "${changed[@]}"; do
  git cat-file -e "$BASE:$f" 2>/dev/null || continue
  hit=0
  while IFS= read -r p; do
    [ -z "$p" ] && continue
    case "$f" in $p*) hit=1 ;; esac
  done < fork/protected.txt
  [ $hit = 1 ] || continue
  cut -f1 fork/allowed-changes.txt | grep -qxF "$f" || bad+=("$f")
done
if [ ${#bad[@]} -gt 0 ]; then
  echo "guard: these files belong to the author's Voice and the fork agreed not to change them:" >&2
  printf '  %s\n' "${bad[@]}" >&2
  echo "Undo the change, or ask the user and add the file with the reason to fork/allowed-changes.txt." >&2
  exit 1
fi
echo "guard: author's Voice untouched beyond fork/allowed-changes.txt"
