#!/usr/bin/env bash
set -euo pipefail

library=$(cd "$(dirname "$0")/.." && pwd)
workspace=$(pwd -P)
temp=$(mktemp -d "${RUNNER_TEMP:-/tmp}/pipeline.XXXXXXXX")
trap 'rm -rf -- "$temp"' EXIT

if [[ -z ${JFR_HOME:-} ]]; then
    JFR_HOME="$temp/distribution"
    "$library/runner/prepare.sh" "$JFR_HOME"
fi
jfr=$(realpath "$JFR_HOME")
if [[ -x "$jfr/app/bin/jenkinsfile-runner" ]]; then
    app="$jfr/app/bin/jenkinsfile-runner"
    war="$jfr/app/jenkins"
    plugins="$jfr/plugins"
else
    app="$jfr/app/target/appassembler/bin/jenkinsfile-runner"
    war="$jfr/vanilla-package/target/war/jenkins.war"
    plugins="$jfr/vanilla-package/target/plugins"
fi
[[ -x "$app" && -e "$war" && -d "$plugins" ]] || {
    echo "Incomplete Jenkinsfile Runner distribution. Build the source tree with mvn -DskipTests package." >&2
    exit 1
}

# Jenkins expands plugins in place. Give concurrent runs separate writable
# directories and keep a prebuilt distribution read-only.
mkdir "$temp/job" "$temp/library" "$temp/runtime-plugins"
for plugin in "$plugins"/*.[hj]pi; do
    [[ -f "$plugin" ]] || continue
    file=${plugin##*/}
    cp "$plugin" "$temp/runtime-plugins/${file%.*}.jpi"
done

# The action already contains the selected revision. No network or Git token
# is needed for Jenkins to load it, including in private repositories.
cp -R "$library"/{src,vars,resources} "$temp/library/"
git -C "$temp/library" init -q -b master
git -C "$temp/library" add -f src vars resources
git -C "$temp/library" -c user.name=CI -c user.email=ci@localhost commit -qm library
export PIPELINE_LIBRARY_URL="file://$temp/library"
export CASC_JENKINS_CONFIG="$library/runner/jenkins.yaml${PIPELINE_CASC:+,$PIPELINE_CASC}"
export PIPELINE_RUNTIME="${PIPELINE_RUNTIME:-standalone}"

# Keep JFR's filesystem SCM separate from the caller's pre-checked-out tree.
if [[ -n ${1:-} ]]; then
    cp -- "$1" "$temp/job/Jenkinsfile"
else
    printf "%s\n" "@Library('jenkins-pipelines') _" 'ciPipeline()' > "$temp/job/Jenkinsfile"
fi

# Keep Jenkins sibling directories (@libs, @tmp) under the temporary root.
ln -s "$workspace" "$temp/workspace"
export JAVA_OPTS="${JAVA_OPTS:-} -Dhudson.plugins.git.GitSCM.ALLOW_LOCAL_CHECKOUT=true"
"$app" -w "$war" -p "$temp/runtime-plugins" -f "$temp/job/Jenkinsfile" --runWorkspace "$temp/workspace"
