#!/usr/bin/env bash
set -euo pipefail
requirements=${1:?Expected a Galaxy requirements file}
[[ -f "$requirements" ]] || { echo "Missing Galaxy requirements: $requirements" >&2; exit 1; }
version=$(ansible-galaxy --version)
digest=$(printf '%s\n' "${version%%$'\n'*}" "$(sha256sum < "$requirements")" "$(sha256sum < "$0")" | sha256sum)
key="galaxy-v1-$RUNNER_OS-$RUNNER_ARCH-${digest%% *}"
root="$RUNNER_TEMP/$key"
case ${2:-} in
  key)
    printf 'key=%s\npath=%s\n' "$key" "$root" >> "$GITHUB_OUTPUT"
    ;;
  install|restore)
    export ANSIBLE_ROLES_PATH="$root/roles"
    export ANSIBLE_COLLECTIONS_PATH="$root/collections"
    if [[ $2 == install ]]; then
      rm -rf -- "$root"
      mkdir -p "$ANSIBLE_ROLES_PATH" "$ANSIBLE_COLLECTIONS_PATH"
      ANSIBLE_COLLECTIONS_SCAN_SYS_PATH=false ansible-galaxy install -r "$requirements"
      touch "$root/.complete"
    fi
    test -f "$root/.complete"
    printf 'ANSIBLE_ROLES_PATH=%s\nANSIBLE_COLLECTIONS_PATH=%s\n' \
      "$ANSIBLE_ROLES_PATH" "$ANSIBLE_COLLECTIONS_PATH" >> "$GITHUB_ENV"
    ;;
  *) exit 2 ;;
esac
