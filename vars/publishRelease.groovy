/**
 * Publish build artifacts to the release registry — the source of truth for
 * deployments. Extensible per provider (github | jfrog | nexus); GitHub
 * Releases is the built-in implementation.
 *
 * Config (under stages.release.publish):
 *
 *   publish:
 *     provider: github            # github (only provider for now)
 *     credentialsId: github       # username/password credential (PAT)
 *     artifacts:                  # workspace paths, ${VAR}-expanded
 *       - dist/rlist-linux-amd64
 *
 * Runs on formal builds only (ciPipeline gates on RELEASE_TYPE): tag builds
 * (v*) publish a full release, branch builds (e.g. master) auto-create the
 * v<RELEASE_VERSION> tag and publish a prerelease.
 *
 * Requires the `gh` CLI on the agent (jenkins-build-agent has it).
 */

import org.pipeline.utils.EnvTemplate

def call(Map config) {
    def pc = config.stages?.release?.publish
    if (!pc) {
        return
    }
    def provider = (pc.provider ?: 'github').toString().toLowerCase()
    if (provider != 'github') {
        error("Unsupported release publisher: '${provider}'. Supported: github")
    }

    def artifacts = EnvTemplate.resolveList(pc.artifacts ?: [], this)
    def helm = pc.helm ?: [:]
    def charts = []
    if (helm.enabled == true) {
        charts = config.helmPackages ?: []
        if (!charts || config.stages.build?.tool != 'helm') {
            error('release.publish.helm requires packages produced by tool: helm in this run')
        }
        artifacts.addAll(charts)
    }
    if (!artifacts) {
        echo('[Publish] no artifacts configured; skipping')
        return
    }

    String tag = "v${env.RELEASE_VERSION}"
    String repo = githubRepo()
    if (!(tag ==~ /v[A-Za-z0-9_.+-]+/) || !(repo ==~ /[A-Za-z0-9_.-]+\/[A-Za-z0-9_.-]+/)) {
        error('Invalid GitHub release version or repository')
    }
    if (artifacts.any { !it || it.startsWith('-') }) error('Expected explicit release artifact paths')
    if (charts && helm.repositoryIndex == true) {
        String url = helm.repositoryUrl ?: "https://${repo.split('/')[0]}.github.io/${repo.split('/')[1]}"
        withEnv(["REPO_URL=${url}", "DOWNLOAD_URL=https://github.com/${repo}/releases/download/${tag}"]) {
            sh(label: 'Prepare Helm repository index', script: '''#!/bin/bash
set -euo pipefail
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
mkdir "$tmp/charts"
code=$(curl -fsSL --retry 3 --proto '=https' --proto-redir '=https' -o "$tmp/previous.yaml" -w '%{http_code}' "${REPO_URL%/}/index.yaml") || [[ $code == 404 ]]
merge=()
case "$code" in
    200) merge=(--merge "$tmp/previous.yaml") ;;
    404) echo 'Starting a new Helm repository index' ;;
    *) exit 1 ;;
esac
cp -- ''' + paths(charts) + ''' "$tmp/charts/"
helm repo index "$tmp/charts" --url "$DOWNLOAD_URL" "${merge[@]}"
mkdir -p dist/helm-pages
mv -T "$tmp/charts/index.yaml" dist/helm-pages/index.yaml
''')
        }
    }
    echo("[Publish] ${repo} tag=${tag} artifacts=${artifacts.size()}")
    def publish = {
        withEnv(["RELEASE_REPO=${repo}", "RELEASE_TAG=${tag}"]) {
            sh(label: 'Publish GitHub release', script: '''#!/bin/bash
set -euo pipefail
set -- ''' + paths(artifacts) + '''
for file; do test -f "$file" || { echo "Missing artifact: $file" >&2; exit 1; }; done
target=$(git rev-parse HEAD)
published=false
if gh release view "$RELEASE_TAG" -R "$RELEASE_REPO" >/dev/null 2>&1; then published=true; fi
if "$published" || [[ -n "${TAG_NAME:-}" ]]; then
    existing=$(gh api "repos/$RELEASE_REPO/commits/$RELEASE_TAG" --jq .sha)
    [[ $existing == "$target" ]] || { echo 'Release tag points to a different commit' >&2; exit 1; }
fi
if "$published"; then
    gh release upload "$RELEASE_TAG" -R "$RELEASE_REPO" --clobber "$@"
else
    gh release create "$RELEASE_TAG" -R "$RELEASE_REPO" --title "$RELEASE_TAG" --generate-notes ''' +
                (env.TAG_NAME ? '--verify-tag' : '--target "$target" --prerelease') + ''' "$@"
fi
''')
        }
    }
    if (env.PIPELINE_RUNTIME == 'github-actions' && !pc.credentialsId) {
        if (!env.GH_TOKEN) error('Pass GH_TOKEN with contents: write on a trusted GitHub release job')
        publish()
    } else {
        withCredentials([usernamePassword(credentialsId: pc.credentialsId ?: 'github',
            usernameVariable: 'GH_USER', passwordVariable: 'GH_TOKEN')]) { publish() }
    }
}

private String paths(List files) {
    files.collect { file -> "'" + file.replace("'", "'\"'\"'") + "'" }.join(' ')
}

private String githubRepo() {
    def url = env.GIT_URL
    if (!url) {
        // Multibranch jobs don't always export GIT_URL — fall back to the
        // job's SCM configuration.
        try {
            url = scm.getUserRemoteConfigs()[0]?.getUrl()
        } catch (ignored) {
            // scm not bound (non-multibranch context)
        }
    }
    url = (url ?: '').replaceAll(/\.git$/, '')
    if (url.startsWith('git@github.com:')) {
        url = url.replace('git@github.com:', 'https://github.com/')
    }
    if (!url.startsWith('https://github.com/')) {
        error("publishRelease: cannot resolve a GitHub repository URL (GIT_URL=${env.GIT_URL})")
    }
    return url.substring('https://github.com/'.length())
}
