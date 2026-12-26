#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
unset JFR_PLUGINS_FILE
base=$(runner/prepare.sh --key)
export JFR_PLUGINS_FILE="$tmp/plugins.txt"
cp runner/ansible-plugins.txt "$JFR_PLUGINS_FILE"
plugins=$(runner/prepare.sh --key)
[[ $plugins != "$base" ]]
[[ $plugins == "$(runner/prepare.sh --key)" ]]
[[ $plugins != "$(RUNNER_ARCH=other runner/prepare.sh --key)" ]]
echo 'junit:1.0' >> "$JFR_PLUGINS_FILE"
[[ $plugins != "$(runner/prepare.sh --key)" ]]
for entry in ansible ansible:latest ansible:https://example.org/a.hpi junit:2.0; do
    echo "$entry" >> "$JFR_PLUGINS_FILE"
    if runner/prepare.sh --key >/dev/null 2>&1; then
        echo "Unexpectedly accepted $entry" >&2
        exit 1
    fi
    sed -i '$d' "$JFR_PLUGINS_FILE"
done
echo 'Cache key and plugin manifest tests passed'
