#!/usr/bin/env bash
# Assemble a reusable distribution independently of the checkout and job secrets.
set -euo pipefail
image=ghcr.io/jenkinsci/jenkinsfile-runner@sha256:1fdf38e99b60286b12356ae165d4539c626b9f43fcf78aca208cf8fc5585cd37
manifest=${JFR_PLUGINS_FILE:-}
if [[ -n $manifest ]]; then
    [[ -f $manifest && -r $manifest ]] || { echo "Cannot read plugins file: $manifest" >&2; exit 1; }
    # Only pinned update-center entries. Don't accept URLs, floating versions or CLI flags.
    awk '
        /^[[:space:]]*(#|$)/ {next}
        !/^[a-zA-Z0-9][a-zA-Z0-9_.-]*:[0-9][a-zA-Z0-9_.+-]*$/ {
            print "Expected plugin-id:version at line " NR > "/dev/stderr"; exit 1
        }
        {split($0, parts, ":"); if (seen[parts[1]]++) {
            print "Duplicate plugin at line " NR > "/dev/stderr"; exit 1
        }}
    ' "$manifest"
fi

if [[ ${1:-} == --key ]]; then
    # Hash the extractor (including the image digest) and the requested plugin pins.
    fingerprint=$({ sha256sum < "$0"; if [[ -n $manifest ]]; then sha256sum < "$manifest"; fi; } | sha256sum)
    printf 'jfr-v1-%s-%s-%s\n' "${RUNNER_OS:-$(uname -s)}" "${RUNNER_ARCH:-$(uname -m)}" "${fingerprint%% *}"
    exit 0
fi

dest=${1:?Provide an empty destination directory}
mkdir -p "$dest"
dest=$(realpath "$dest")
[[ -z $(ls -A "$dest") ]] || { echo "Nonempty JFR destination: $dest" >&2; exit 1; }
tmp=$(mktemp -d "${RUNNER_TEMP:-/tmp}/jfr-build.XXXXXXXX")
container=''
cleanup() {
    if [[ -n $container ]]; then docker rm -v "$container" >/dev/null || true; fi
    rm -rf -- "$tmp"
}
trap cleanup EXIT
container=$(docker create "$image")
docker cp "$container:/app" "$tmp/app"
docker cp "$container:/usr/share/jenkins/ref/plugins" "$tmp/bundled"
mkdir "$tmp/plugins"
# Expanded directories are runtime state. Keep every archive, using Jenkins' preferred suffix.
shopt -s nullglob
for plugin in "$tmp/bundled"/*.[hj]pi; do
    file=${plugin##*/}
    target="$tmp/plugins/${file%.*}.jpi"
    [[ ! -e $target ]] || { echo "Duplicate bundled plugin: $file" >&2; exit 1; }
    mv "$plugin" "$target"
done
app="$tmp/app/bin/jenkinsfile-runner"
war="$tmp/app/jenkins"
[[ -x $app && -d $war && -f $tmp/plugins/workflow-cps.jpi ]] || {
    echo "Incomplete Jenkinsfile Runner distribution" >&2; exit 1
}
bundled=("$tmp/plugins"/*.jpi)
echo "Collected ${#bundled[@]} bundled Jenkins plugins"

if [[ -n $manifest ]]; then
    grep -Ev '^[[:space:]]*(#|$)' "$manifest" > "$tmp/plugins.txt" || [[ $? == 1 ]]
fi
if [[ -s $tmp/plugins.txt ]]; then
    core=$(sed -n 's/^Jenkins-Version: //p' "$war/META-INF/MANIFEST.MF" | tr -d '\r')
    [[ -n $core ]] || { echo 'Missing Jenkins core version' >&2; exit 1; }
    export JAVA_HOME="${JAVA_HOME_21_X64:-${JAVA_HOME_21_ARM64:-${JAVA_HOME:-}}}"
    "${JAVA_HOME:+$JAVA_HOME/bin/}java" -jar "$tmp/app/bin/jenkins-plugin-manager.jar" \
        --jenkins-version "$core" --latest false --plugin-download-directory "$tmp/plugins" \
        --plugin-file "$tmp/plugins.txt"

    # The manager can keep a newer installed version instead of a requested downgrade.
    while IFS=: read -r id version; do
        actual=$(unzip -p "$tmp/plugins/$id.jpi" META-INF/MANIFEST.MF | sed -n 's/^Plugin-Version: //p' | tr -d '\r')
        [[ $actual == "$version" ]] || {
            echo "Requested $id:$version, installed $actual. Check the bundled version and dependencies." >&2
            exit 1
        }
    done < "$tmp/plugins.txt"

    # Optional dependencies already in the image can still prevent startup.
    # Use a disposable copy, with no job configuration, before saving the cache.
    mkdir "$tmp/check"
    cp -r "$tmp/plugins" "$tmp/check/plugins"
    echo "echo 'Checking Jenkins plugins'" > "$tmp/check/Jenkinsfile"
    if ! env -u CASC_JENKINS_CONFIG "$app" -w "$war" -p "$tmp/check/plugins" \
        -f "$tmp/check/Jenkinsfile" >"$tmp/check.log" 2>&1 ||
        grep -Eq 'Failed Loading plugin|Failed to load:|Failed to load plugin' "$tmp/check.log"; then
        cat "$tmp/check.log" >&2
        exit 1
    fi
fi
for plugin in "${bundled[@]}"; do
    [[ -s $plugin ]] || { echo "Missing bundled plugin: ${plugin##*/}" >&2; exit 1; }
done
# Plugin Manager can also leave .bak files. Cache only plugin archives.
mkdir "$dest/plugins"
mv "$tmp/plugins"/*.jpi "$dest/plugins/"
mv "$tmp/app" "$dest/"
