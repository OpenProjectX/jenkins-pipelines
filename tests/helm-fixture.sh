#!/usr/bin/env bash
# Run in a disposable workspace. Never contact GitHub or a cluster to publish.
set -euo pipefail
mkdir -p charts test-bin dist/helm
touch dist/helm/stale.tgz
for name in web worker; do
    mkdir -p "charts/$name/templates"
    printf 'apiVersion: v2\nname: %s\nversion: 0.1.0\n' "$name" > "charts/$name/Chart.yaml"
    cat > "charts/$name/templates/config.yaml" <<'YAML'
apiVersion: v1
kind: ConfigMap
metadata:
  name: {{ .Release.Name }}
data:
  version: {{ .Chart.AppVersion | quote }}
YAML
done
cat >helmfile.yaml <<'YAML'
releases:
  - name: web
    chart: ./charts/web
  - name: worker
    chart: ./charts/worker
YAML
cat >test-bin/gh <<'SH'
#!/usr/bin/env bash
set -eu
echo "$*" >> gh.log
case "$1 $2" in
    'release view') test -f created ;;
    'release create') touch created ;;
    'release upload') test -f created ;;
    'api repos/example/charts/commits/v1.2.3') git rev-parse HEAD ;;
    *) exit 2 ;;
esac
SH
cat >test-bin/curl <<'SH'
#!/usr/bin/env bash
set -eu
while [[ $1 != -o ]]; do shift; done
if [[ -f previous.yaml ]]; then
    cp previous.yaml "$2"
    printf 200
else
    printf 404
    exit 22
fi
SH
chmod +x test-bin/*
