package org.pipeline.build

import org.pipeline.utils.EnvTemplate

/** Produce an explicit list of this build's packages, even in a reused workspace. */
class HelmBuilder implements BuildTool, Serializable {
    private final def steps

    HelmBuilder(steps) {
        this.steps = steps
    }

    @Override
    void build(Map config) {
        def hc = config.stages.build.helm ?: [:]
        def charts = EnvTemplate.resolveList(hc.charts, steps)
        if (!charts || charts.any { !it.trim() }) {
            steps.error('build.helm.charts must list at least one chart directory')
        }
        String release = steps.env.RELEASE_VERSION ?: ''
        // Branch builds can have a non-SemVer release ID. Preserve Chart.yaml in that case.
        String version = hc.containsKey('version') ? EnvTemplate.resolve(hc.version, steps) :
            (release ==~ /[0-9]+\.[0-9]+\.[0-9]+([-+].+)?/ ? release : '')
        if (steps.env.RELEASE_TYPE == 'formal' && !hc.containsKey('version') && !version) {
            steps.error('Helm releases require a SemVer release version or explicit build.helm.version')
        }
        String appVersion = hc.containsKey('appVersion') ? EnvTemplate.resolve(hc.appVersion, steps) : release
        def packages = []
        for (String chart : charts) {
            steps.withEnv(["CHART_DIR=${chart}", "CHART_VERSION=${version}", "CHART_APP_VERSION=${appVersion}"]) {
                String file = steps.sh(label: "Package ${chart}", returnStdout: true, script: '''#!/bin/sh
set -eu
mkdir -p dist/helm
tmp=$(mktemp -d dist/helm/.package.XXXXXXXX)
trap 'rm -rf -- "$tmp"' EXIT
chart=$(realpath -- "$CHART_DIR")
helm dependency build "$chart" >&2
helm lint "$chart" >&2
set -- helm package "$chart" --destination "$tmp"
if [ -n "$CHART_VERSION" ]; then set -- "$@" --version "$CHART_VERSION"; fi
if [ -n "$CHART_APP_VERSION" ]; then set -- "$@" --app-version "$CHART_APP_VERSION"; fi
"$@" >&2
set -- "$tmp"/*.tgz
test "$#" = 1 && test -f "$1" || exit 1
file="dist/helm/${1##*/}"
mv -T "$1" "$file"
echo "$file"
''').trim()
                if (packages.contains(file)) steps.error("Duplicate Helm package: ${file}")
                packages.add(file)
            }
        }
        config.helmPackages = packages
    }

    @Override
    void test(Map config) {
        for (String file : config.helmPackages ?: []) {
            steps.withEnv(["CHART_PACKAGE=${file}"]) {
                steps.sh(label: "Render ${file}", script: 'helm template smoke "$CHART_PACKAGE" >/dev/null')
            }
        }
    }
}
