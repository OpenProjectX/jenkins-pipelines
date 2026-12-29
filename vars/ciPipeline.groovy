/**
 * Main CI pipeline entry point for the shared library.
 *
 * Usage in downstream Jenkinsfile:
 *
 *   @Library('jenkins-pipelines') _
 *   ciPipeline()
 *
 * With an agent label, custom workflow file, or runtime overrides:
 *
 *   ciPipeline(
 *     agent: 'gradle-long-running', // pod template label, e.g. all-in-one jnlp build agent
 *     workflowFile: 'custom.yaml',
 *     overrides: [options: [timeout: 30]]
 *   )
 *
 * The agent label MUST be passed here (not in the YAML): the workflow file can
 * only be read after a workspace exists, which is after node allocation. With
 * no agent param the build runs on any available node / default cloud template.
 *
 * Configuration is loaded from .jenkins/workflows/ci.yaml in the consuming repo.
 */

import org.pipeline.config.YamlConfigLoader
import org.pipeline.prgate.PrGateFactory
import org.pipeline.utils.Logger
import org.pipeline.runtime.PipelineRuntime

def call(Map params = [:]) {
    def runtime = new PipelineRuntime(params.runtime ?: env.PIPELINE_RUNTIME ?: 'jenkins')
    // A Jenkinsfile Runner process has only its built-in executor.
    node(runtime.managed ? params.agent as String : null) {
        withEnv(runtime.environment(env)) {
            runPipeline(params, runtime)
        }
    }
}

private void runPipeline(Map params, PipelineRuntime runtime) {
    def log = new Logger(this)
    def config

    try {
        stage('Checkout') {
            runtime.checkout(this, params)
            config = new YamlConfigLoader(this).load(params)

            runtime.configureJob(this, config)
            checkoutStage(config)
        }

        if (params.containsKey('rollbackEnvironment')) {
            if (runtime.isPullRequest(env) || env.CHANGE_ID) error('Rollback unavailable in pull requests')
            stage('Rollback') {
                this.deployStage.rollback(config, params.rollbackEnvironment as String)
            }
            return
        }

        timeout(time: config.options?.timeout ?: 60, unit: 'MINUTES') {
            runtime.runStages(this) {

                if (config.stages?.release?.enabled == true) {
                    stage('Release') {
                        releaseStage(config)
                    }
                }

                if (config.stages?.build?.enabled != false) {
                    stage('Build') {
                        buildStage(config)
                    }
                }

                if (config.stages?.'unit-test'?.enabled != false) {
                    stage('Unit Test') {
                        unitTestStage(config)
                    }
                }

                // Publish release artifacts to the registry (source of truth
                // for deployments) — formal builds only, before any deploy.
                if (!runtime.isPullRequest(env) && config.stages?.release?.publish && env.RELEASE_TYPE == 'formal') {
                    stage('Publish') {
                        publishRelease(config)
                    }
                }

                def sc = config.stages?.scan
                if (sc && (sc.sonar?.enabled != false || sc.trivy?.enabled == true)) {
                    stage('Scan') {
                        scanStage(config)
                    }
                }

                if (!runtime.isPullRequest(env) && config.stages?.deploy?.enabled != false) {
                    stage('Deploy') {
                        deployStage(config)
                    }
                }

                if (config.stages?.'integration-test'?.enabled == true) {
                    stage('Integration Test') {
                        integrationTestStage(config)
                    }
                }

                if (runtime.managed && config.stages?.'pr-gate'?.enabled != false && env.CHANGE_ID) {
                    stage('PR Gate') {
                        prGateStage(config)
                    }
                }

            }
        }

        currentBuild.result = currentBuild.result ?: 'SUCCESS'

    } catch (e) {
        currentBuild.result = 'FAILURE'
        log.error("Pipeline FAILED — ${env.JOB_NAME} #${env.BUILD_NUMBER} — ${env.BUILD_URL}")
        throw e
    } finally {
        if (runtime.managed && config && config.stages?.'pr-gate'?.enabled != false && env.CHANGE_ID) {
            def result   = currentBuild.result ?: 'SUCCESS'
            def provider = config.stages.'pr-gate'.provider ?: 'github'
            try {
                new PrGateFactory(this).create(provider).notify(result, config)
            } catch (notifyErr) {
                log.warn("PR gate notification failed: ${notifyErr.message}")
            }
        }
        if (runtime.managed) cleanWs notFailBuild: true
    }
}
