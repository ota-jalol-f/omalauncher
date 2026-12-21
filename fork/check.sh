#!/usr/bin/env bash
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
cd "$ROOT"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-25-openjdk-amd64}"
fork/guard.sh
./gradlew -q :owl:owlJar :app:assembleFossDebug :app:lintFossDebug :app:lintPlayDebug
rm -rf app/build/test-results owl/build/test-results
./gradlew -q --continue :owl:test :app:testFossDebugUnitTest || true
ran=$(ls app/build/test-results/*/*.xml owl/build/test-results/*/*.xml 2>/dev/null | wc -l)
[ "$ran" -gt 100 ] || { echo "check: the tests didn't run ($ran results)" >&2; exit 1; }
failed=$(grep -lE '<failure|<error ' app/build/test-results/*/*.xml owl/build/test-results/*/*.xml | grep -v 'TEST-dev.omalauncher.net.WebSocketConnectTest.xml' || true)
[ -z "$failed" ] || { echo "check: failing tests:" >&2; echo "$failed" >&2; exit 1; }
for f in fork/samples/*.owl; do java -jar owl/build/cli/owl.jar check "$f" >/dev/null; done
echo "check: all green (WebSocketConnectTest needs the network and is ignored)"
