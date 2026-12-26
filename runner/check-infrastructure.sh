#!/usr/bin/env bash
# For credential-free GitHub-hosted jobs on Linux x64.
set -euo pipefail
[[ $(uname -sm) == "Linux x86_64" ]] || { echo "Expected Linux x64" >&2; exit 1; }
tools=$(mktemp -d)
trap 'rm -rf -- "$tools"' EXIT
fetch() {
    curl --proto '=https' --proto-redir '=https' --retry 3 -fsSL "$1" -o "$tools/$2"
    echo "$3  $tools/$2" | sha256sum --check
}
fetch https://github.com/gitleaks/gitleaks/releases/download/v8.30.1/gitleaks_8.30.1_linux_x64.tar.gz leaks.tar.gz 551f6fc83ea457d62a0d98237cbad105af8d557003051f41f3e7ca7b3f2470eb
fetch https://github.com/terraform-linters/tflint/releases/download/v0.66.0/tflint_linux_amd64.zip lint.zip 22be11cadc25cd02401e94c0ccc91aa63467debb8485c2a755d98f4c0a9d1e2e
tar -xzf "$tools/leaks.tar.gz" -C "$tools" gitleaks
unzip -q "$tools/lint.zip" tflint -d "$tools"
printf '[extend]\nuseDefault = true\n' > "$tools/leaks.toml"
touch "$tools/lint.hcl"
for root in "${@:-.}"; do
    (
        cd "$root"
        "$tools/gitleaks" dir --config "$tools/leaks.toml" --redact --no-banner .
        "$tools/tflint" --config="$tools/lint.hcl" --recursive
    )
done
