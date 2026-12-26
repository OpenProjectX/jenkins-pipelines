#!/usr/bin/env bash
# In a disposable git checkout, exercise the default Gradle commands without
# downloading Gradle or requiring access to a dependency registry.
set -euo pipefail
if [[ -e gradlew || -e .jenkins/workflows/ci.yaml ]]; then
    echo 'Run the fixture in a disposable checkout without gradlew or ci.yaml.' >&2
    exit 1
fi
mkdir -p .jenkins/workflows
cat > .jenkins/workflows/ci.yaml <<'YAML'
name: runner-smoke
stages:
  release:
    enabled: true
  build:
    archiveArtifacts: build/hello.txt
YAML
cat > gradlew <<'SH'
#!/usr/bin/env bash
set -euo pipefail
test -n "$RELEASE_VERSION"
test "$(git rev-parse --short=12 HEAD)" = "$SHORT_SHA"
if [[ "$PIPELINE_RUNTIME" == github-actions ]]; then
    test "$BUILD_NUMBER" = "$GITHUB_RUN_NUMBER"
    test "$GIT_COMMIT" = "$(git rev-parse HEAD)"
fi
case "$1" in
  clean)
    mkdir -p build
    echo 'class Hello { public static void main(String[] args) { System.out.println("hello"); } }' > build/Hello.java
    javac -d build build/Hello.java
    java -cp build Hello > build/hello.txt
    ;;
  test)
    grep -qx hello build/hello.txt
    mkdir -p build/test-results/test
    echo '<testsuite name="runner" tests="1" failures="0"><testcase classname="Hello" name="hello"/></testsuite>' > build/test-results/test/TEST-Hello.xml
    ;;
  *) exit 1 ;;
esac
SH
chmod +x gradlew
