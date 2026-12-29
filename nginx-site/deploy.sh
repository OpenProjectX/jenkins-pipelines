#!/usr/bin/env bash
set -euo pipefail
[[ "$GITHUB_REF" == refs/heads/master && "$GITHUB_EVENT_NAME" =~ ^(push|workflow_dispatch)$ ]]
[[ "$HOST" =~ ^[a-zA-Z0-9][a-zA-Z0-9.-]*$ && "$GITHUB_SHA" =~ ^[0-9a-f]{40}$ ]]
[[ -n "$SITE_KEY" && -n "$GH_TOKEN" ]]
umask 077
dir=$(mktemp -d)
trap 'rm -rf -- "$dir"' EXIT
# Deploy only the committed files from the triggering revision.
git show "$GITHUB_SHA:$SITE" >"$dir/site"
git show "$GITHUB_SHA:$HOST_KEYS" >"$dir/known_hosts"
test -s "$dir/site" && test -s "$dir/known_hosts" || exit 1
printf '%s\n' "$SITE_KEY" >"$dir/key"
unset SITE_KEY
digest=$(sha256sum <"$dir/site")
test "$(gh api "repos/$GITHUB_REPOSITORY/commits/master" --jq .sha)" = "$GITHUB_SHA" || {
  echo "Refusing to deploy a superseded revision" >&2
  exit 1
}
unset GH_TOKEN
timeout 150 ssh -T -F /dev/null -o BatchMode=yes -o IdentitiesOnly=yes -o ConnectTimeout=15 \
  -o StrictHostKeyChecking=yes -o UserKnownHostsFile="$dir/known_hosts" -o GlobalKnownHostsFile=/dev/null \
  -i "$dir/key" "root@$HOST" nginx-site "$GITHUB_SHA" "${digest%% *}" <"$dir/site"
