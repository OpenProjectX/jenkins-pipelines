package org.pipeline.deploy

import org.pipeline.utils.EnvTemplate

class HelmDeployer implements Deployer, Serializable {
    private final def steps

    HelmDeployer(steps) {
        this.steps = steps
    }

    @Override
    void deploy(Map environment, Map config) {
        def hc         = environment.helm ?: [:]
        def release    = EnvTemplate.resolve(hc.release ?: environment.name, steps)
        def namespace  = EnvTemplate.resolve(hc.namespace ?: 'default', steps)
        def chart      = EnvTemplate.resolve(hc.chart ?: './chart', steps)
        def extraArgs  = hc.extraArgs  ?: '--wait --timeout 10m'
        def kubeCtx    = EnvTemplate.resolve(hc.kubeContext, steps)
        def ctxArg     = kubeCtx ? "--kube-context ${kubeCtx}" : ''
        def valuesArgs = EnvTemplate.resolveList(hc.values ?: [], steps).collect { "-f ${shellQuote(it)}" }.join(' ')
        def setArgs    = buildSetArgs(hc.set ?: [:])
        def credId     = environment.kubeCredentialsId ?: config.stages?.deploy?.kubeCredentialsId

        withKubeCredentials(credId) {
            steps.sh(label: "Helm Deploy [${environment.name}]", script: """
                helm upgrade --install ${release} ${chart} \\
                  --namespace ${namespace} --create-namespace \\
                  ${ctxArg} ${valuesArgs} ${setArgs} ${extraArgs}
            """.stripIndent().trim())
        }
    }

    private Integer baseline

    void captureRevision(Map environment, Map config) {
        def row = currentRelease(environment, config)
        if (row && row.status != 'deployed') {
            steps.error('Automatic rollback requires a healthy deployed Helm baseline')
        }
        baseline = row ? row.revision as Integer : 0
    }

    private Map currentRelease(Map environment, Map config) {
        def hc = environment.helm ?: [:]
        def release = EnvTemplate.resolve(hc.release ?: environment.name, steps)
        def namespace = EnvTemplate.resolve(hc.namespace ?: 'default', steps)
        def ctx = EnvTemplate.resolve(hc.kubeContext, steps)
        def context = ctx ? "--kube-context ${shellQuote(ctx)}" : ''
        def credId = environment.kubeCredentialsId ?: config.stages?.deploy?.kubeCredentialsId
        String output
        withKubeCredentials(credId) {
            output = steps.sh(label: "Helm revision [${environment.name}]", returnStdout: true,
                script: "helm list --namespace ${shellQuote(namespace)} ${context} --filter ${shellQuote('^' + release + '$')} -o json")
        }
        return findRelease(output, release)
    }

    @NonCPS
    private static Map findRelease(String output, String release) {
        new groovy.json.JsonSlurperClassic().parseText(output).find { it.name == release }
    }

    @Override
    void rollback(Map environment, Map config) {
        def hc        = environment.helm ?: [:]
        def release   = EnvTemplate.resolve(hc.release ?: environment.name, steps)
        def namespace = EnvTemplate.resolve(hc.namespace ?: 'default', steps)
        def kubeCtx   = EnvTemplate.resolve(hc.kubeContext, steps)
        def ctxArg    = kubeCtx ? "--kube-context ${kubeCtx}" : ''
        def credId    = environment.kubeCredentialsId ?: config.stages?.deploy?.kubeCredentialsId

        if (baseline != null) {
            def row = currentRelease(environment, config)
            if (!baseline || !row || (row.revision as Integer) != baseline + 1 || row.status != 'failed') {
                steps.error('No single failed Helm revision following a deployed baseline. Skipping rollback.')
            }
        }
        withKubeCredentials(credId) {
            steps.sh(label: "Helm Rollback [${environment.name}]", script:
                "helm rollback ${release} ${baseline ?: 0} --wait --namespace ${namespace} ${ctxArg}".trim()
            )
        }
    }

    private String buildSetArgs(Map setMap) {
        EnvTemplate.resolveMap(setMap, steps)?.collect { k, v -> "--set ${k}=${shellQuote(v as String)}" }?.join(' ') ?: ''
    }

    private static String shellQuote(String value) {
        "'${value.replace("'", "'\"'\"'")}'"
    }

    private void withKubeCredentials(String credId, Closure body) {
        if (credId) {
            steps.withCredentials([steps.file(credentialsId: credId, variable: 'KUBECONFIG')]) {
                body()
            }
        } else {
            body()
        }
    }
}
