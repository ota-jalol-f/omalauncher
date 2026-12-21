#!/usr/bin/env bash
set -euo pipefail

usage() { echo "usage: fork/release.sh [--ci] <build number> [notes]" >&2; exit 2; }
CI=0
if [ "${1:-}" = "--ci" ]; then CI=1; shift; fi
[ $# -ge 1 ] && [[ $1 =~ ^[1-9][0-9]{0,2}$ ]] || usage
BUILD=$1
NOTES=${2:-}
REPO=avalv/omalauncher
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"

[ "$(git branch --show-current)" = avalv ] || { echo "release from the avalv branch" >&2; exit 1; }
[ -z "$(git status --porcelain)" ] || { echo "commit or stash your changes first" >&2; exit 1; }

UPSTREAM=$(sed -n 's/^ *versionName = "\(.*\)"$/\1/p' app/build.gradle.kts | head -1)
VERSION="$UPSTREAM-avalv.$BUILD"
TAG="$VERSION"
git rev-parse -q --verify "refs/tags/$TAG" >/dev/null && { echo "tag $TAG exists; pick the next build number" >&2; exit 1; }
git ls-remote --exit-code --tags origin "refs/tags/$TAG" >/dev/null && { echo "tag $TAG exists on GitHub; pick the next build number" >&2; exit 1; }

BODY=$(mktemp)
trap 'rm -f "$BODY"' EXIT
{
  [ -n "$NOTES" ] && printf '%s\n\n' "$NOTES"
  echo "Omalauncher A $VERSION: upstream $UPSTREAM ($(git rev-parse --short main)) with the fork's changes."
  echo "Package dev.omalauncher.avalv, installs beside the Play version; updates itself from these releases."
  echo
  echo "Fork changes:"
  git log --no-merges --format='- %s' main..HEAD
} > "$BODY"

if [ $CI = 1 ]; then
  fork/check.sh
  git tag -a "$TAG" -F "$BODY"
  git push -q origin avalv "refs/tags/$TAG"
  echo "tagged $TAG; GitHub Actions builds and releases it: https://github.com/$REPO/actions"
  exit 0
fi

export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-25-openjdk-amd64}"
fork/check.sh
./gradlew -q :app:assembleFossRelease -PforkBuild="$BUILD"

mkdir -p dist
APK="dist/omalauncher-avalv-$VERSION.apk"
cp app/build/outputs/apk/foss/release/app-foss-release.apk "$APK"
(cd dist && sha256sum "$(basename "$APK")" > "$(basename "$APK").sha256")
find dist -maxdepth 1 -name 'omalauncher-avalv-*' ! -name "omalauncher-avalv-$VERSION.apk*" -delete

git push -q origin avalv
gh release create "$TAG" -R "$REPO" --target "$(git rev-parse HEAD)" --title "Omalauncher A $VERSION" --notes-file "$BODY" "$APK" "$APK.sha256"
git fetch -q origin "refs/tags/$TAG:refs/tags/$TAG"
echo "released $TAG: https://github.com/$REPO/releases/tag/$TAG"
