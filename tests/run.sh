#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
temp=$(mktemp -d)
trap 'rm -rf -- "$temp"' EXIT
jar=${GROOVY_JAR:-lib/groovy-all-2.4.21.jar}
# Stand in for the annotation Jenkins automatically imports.
echo '@interface NonCPS {}' > "$temp/NonCPS.groovy"
echo "withConfig(configuration) { imports { normal 'NonCPS' } }" > "$temp/config.groovy"
java -cp "$jar" org.codehaus.groovy.tools.FileSystemCompiler --configscript "$temp/config.groovy" \
    -d "$temp" "$temp/NonCPS.groovy" src/org/pipeline/*/*.groovy vars/*.groovy
java -cp "$jar:$temp" groovy.ui.GroovyMain tests/runtime.groovy
java -cp "$jar:$temp" groovy.ui.GroovyMain tests/rollback.groovy
java -cp "$jar:$temp" groovy.ui.GroovyMain tests/builders.groovy
if command -v ansible-playbook >/dev/null; then
    ssh-keygen -q -t ed25519 -N test-passphrase -f "$temp/test-key"
    java -cp "$jar:$temp" groovy.ui.GroovyMain tests/ansible.groovy "$temp"
else
    echo 'Skipping Ansible integration tests (ansible-playbook unavailable)'
fi
