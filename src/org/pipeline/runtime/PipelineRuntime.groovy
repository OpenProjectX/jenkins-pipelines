package org.pipeline.runtime

/** Execution policy is selected before checkout, independently of workflow YAML. */
class PipelineRuntime implements Serializable {
    final String name

    PipelineRuntime(String name) {
        if (!(name in ['jenkins', 'standalone', 'github-actions'])) {
            throw new IllegalArgumentException("Unknown pipeline runtime: ${name}")
        }
        this.name = name
    }

    boolean isManaged() { name == 'jenkins' }

    boolean isPullRequest(def env) {
        name == 'github-actions' && (env.GITHUB_EVENT_NAME in ['pull_request', 'pull_request_target'] ||
            env.GITHUB_HEAD_REF || env.GITHUB_REF?.startsWith('refs/pull/'))
    }

    List<String> environment(def env) {
        def values = ["PIPELINE_RUNTIME=${name}".toString()]
        if (name != 'github-actions') return values

        boolean pr = isPullRequest(env)
        boolean tag = !pr && env.GITHUB_REF_TYPE == 'tag'
        String repo = "${env.GITHUB_SERVER_URL ?: 'https://github.com'}/${env.GITHUB_REPOSITORY}"
        String number = env.PIPELINE_PR_NUMBER
        if (!number && env.GITHUB_REF?.startsWith('refs/pull/')) {
            number = env.GITHUB_REF.tokenize('/')[2]
        }
        def metadata = [
            BRANCH_NAME : tag ? '' : (pr ? env.GITHUB_HEAD_REF : env.GITHUB_REF_NAME),
            GIT_BRANCH  : '',
            TAG_NAME    : tag ? env.GITHUB_REF_NAME : '',
            CHANGE_ID   : pr ? number : '',
            CHANGE_TARGET: pr ? env.GITHUB_BASE_REF : '',
            GIT_URL     : repo,
            BUILD_NUMBER: env.GITHUB_RUN_NUMBER,
            BUILD_URL   : "${repo}/actions/runs/${env.GITHUB_RUN_ID}",
            JOB_NAME    : env.GITHUB_WORKFLOW ?: env.GITHUB_JOB
        ]
        metadata.each { key, value -> values.add("${key}=${value ?: ''}".toString()) }
        values
    }

    void checkout(def steps, Map params) {
        if (params.containsKey('skipCheckout') ? !params.skipCheckout : managed) {
            steps.checkout(steps.scm)
        }
        if (name == 'github-actions') {
            steps.env.GIT_COMMIT = steps.sh(script: 'git rev-parse HEAD', returnStdout: true).trim()
        }
    }

    void configureJob(def steps, Map config) {
        if (!managed) return
        steps.properties([
            steps.buildDiscarder(steps.logRotator(
                numToKeepStr: "${config.options?.buildsToKeep ?: 20}",
                artifactNumToKeepStr: "${config.options?.artifactsToKeep ?: 5}"
            )),
            steps.disableConcurrentBuilds(abortPrevious: config.options?.abortPreviousBuilds ?: false)
        ])
    }

    void runStages(def steps, Closure body) {
        if (managed) {
            steps.ansiColor('xterm') { body() }
        } else {
            body()
        }
    }
}
