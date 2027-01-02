#!/usr/bin/env bash
# Only verified binaries and the diff plugin live in this directory.
set -euo pipefail
case "$(uname -sm)" in
    'Linux x86_64')
        arch=amd64
        helm_sha=ceb5ab7ba9f8e973a79c23fe68b5932dbf4f943cb2de0679aaf54e68794a9ffd
        file_sha=8508bb7791ec5e934810f41f5d4919677819723499153245d182294c103ba563
        diff_sha=41396f43a9cbd78831d72cd28f30e828a2d8f158d0c9c1acacfe1bafbaeb703f ;;
    'Linux aarch64')
        arch=arm64
        helm_sha=1206981b10ab2ec836a94c9b9041712baf465d58bf89841d57366d4e04c80e7d
        file_sha=4cc00f45bfab617804d442c157e9c1cf302ec762508316d2108e501717390aec
        diff_sha=2459d44b46d628e70de79cc3cbf70788f1e97aef6924398628f44452b1245e9b ;;
    *) echo 'Helm setup requires Linux x64 or arm64' >&2; exit 1 ;;
esac
key="helm-$arch-$(sha256sum < "$0" | cut -d' ' -f1)"
dest="$RUNNER_TEMP/$key"
if [[ $1 == key ]]; then
    printf 'key=%s\npath=%s\n' "$key" "$dest" >> "$GITHUB_OUTPUT"
    exit
fi
if [[ $1 == install ]]; then
    tmp=$(mktemp -d)
    trap 'rm -rf -- "$tmp"' EXIT
    fetch() {
        curl -fsSL --proto '=https' --proto-redir '=https' --retry 3 "$1" -o "$tmp/$2"
        echo "$3  $tmp/$2" | sha256sum -c -
    }
    fetch "https://get.helm.sh/helm-v3.22.2-linux-$arch.tar.gz" helm.tgz "$helm_sha"
    fetch "https://github.com/helmfile/helmfile/releases/download/v1.9.0/helmfile_1.9.0_linux_$arch.tar.gz" file.tgz "$file_sha"
    fetch "https://github.com/databus23/helm-diff/releases/download/v3.15.16/helm-diff-linux-$arch.tgz" diff.tgz "$diff_sha"
    mkdir -p "$dest/bin" "$dest/plugins"
    tar -xzf "$tmp/helm.tgz" -C "$dest/bin" --strip-components=1 "linux-$arch/helm"
    tar -xzf "$tmp/file.tgz" -C "$dest/bin" helmfile
    tar -xzf "$tmp/diff.tgz" -C "$dest/plugins" diff/plugin.yaml diff/bin/diff
fi
export PATH="$dest/bin:$PATH" HELM_PLUGINS="$dest/plugins"
"$dest/bin/helm" version --short
"$dest/bin/helmfile" --version
"$dest/bin/helm" diff version
echo "$dest/bin" >> "$GITHUB_PATH"
echo "HELM_PLUGINS=$HELM_PLUGINS" >> "$GITHUB_ENV"
