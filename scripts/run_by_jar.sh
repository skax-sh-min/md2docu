#!/bin/sh
set -eu

usage() {
  echo "Usage: sh scripts/run_by_jar.sh [-b|--build|-cb|--clean-build] [-st|--skip-test] [-- application-arguments...]"
  echo "Without a build option, run the JAR recorded in target/maven-archiver/pom.properties."
  echo "Use -st or --skip-test with a build option to skip test execution."
  echo "Default port: 8085. Set SERVER_PORT or pass -- --server.port=9090."
  echo "The --server.port argument takes precedence over SERVER_PORT."
}

BUILD=
SKIP_TEST=
while [ "$#" -gt 0 ]; do
  case "$1" in
    -h|--help) usage; exit 0 ;;
    -b|--build|-cb|--clean-build)
      [ -z "$BUILD" ] || { echo "run: ERROR: only one build option is allowed" >&2; exit 1; }
      case "$1" in -b|--build) BUILD=build ;; *) BUILD=clean ;; esac
      shift ;;
    -st|--skip-test)
      [ -z "$SKIP_TEST" ] || { echo "run: ERROR: duplicate skip-test option" >&2; exit 1; }
      SKIP_TEST=1
      shift ;;
    --) shift; break ;;
    *) echo "run: ERROR: unknown option: $1" >&2; exit 1 ;;
  esac
done
[ -z "$SKIP_TEST" ] || [ -n "$BUILD" ] || { echo "run: ERROR: --skip-test requires a build option" >&2; exit 1; }
ROOT=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
cd "$ROOT"
command -v java >/dev/null 2>&1 || { echo "run: ERROR: java is required" >&2; exit 1; }
if [ -n "$BUILD" ]; then
  command -v mvn >/dev/null 2>&1 || { echo "run: ERROR: mvn is required to build" >&2; exit 1; }
  CLEAN=
  if [ "$BUILD" = clean ]; then CLEAN=clean; fi
  mvn ${CLEAN:+clean} package ${SKIP_TEST:+-DskipTests}
fi
PROPERTIES=target/maven-archiver/pom.properties
[ -f "$PROPERTIES" ] || { echo "run: ERROR: build metadata not found; run with --build" >&2; exit 1; }
VERSION=$(sed -n 's/^version=//p' "$PROPERTIES" | tr -d '\r')
[ -n "$VERSION" ] || { echo "run: ERROR: build version is missing" >&2; exit 1; }
JAR="target/md2docu-$VERSION.jar"
[ -f "$JAR" ] || { echo "run: ERROR: JAR not found: $JAR" >&2; exit 1; }
echo "run: starting $JAR"
exec java -jar "$JAR" "$@"
