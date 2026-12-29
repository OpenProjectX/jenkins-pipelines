package org.pipeline.deploy

import org.pipeline.utils.EnvTemplate

class KustomizeDeployer implements Deployer, Serializable {
    private final def steps

    KustomizeDeployer(steps) {
        this.steps = steps
    }

    @Override
    void deploy(Map environment, Map config) {
        def kc        = environment.kustomize ?: [:]
        def resource = environment.rollback?.enabled ? "deployment/${kc.deployment}" : 'deployment'
        def path      = EnvTemplate.resolve(kc.path ?: './k8s', steps)
        def namespace = EnvTemplate.resolve(kc.namespace ?: 'default', steps)
        def kubeCtx   = EnvTemplate.resolve(kc.kubeContext, steps)
        def ctxArg    = kubeCtx ? "--context ${kubeCtx}" : ''
        def credId    = environment.kubeCredentialsId ?: config.stages?.deploy?.kubeCredentialsId

        withKubeCredentials(credId) {
            steps.sh(label: "Kustomize Deploy [${environment.name}]", script: """
                kubectl apply -k ${path} --namespace ${namespace} ${ctxArg}
                kubectl rollout status ${resource} --namespace ${namespace} ${ctxArg} --timeout=10m
            """.stripIndent().trim())
        }
    }

    private Map baseline

    void captureRevision(Map environment, Map config) {
        baseline = revision(environment, config)
    }

    private Map revision(Map environment, Map config) {
        def kc = environment.kustomize
        def namespace = EnvTemplate.resolve(kc.namespace ?: 'default', steps)
        def ctx = EnvTemplate.resolve(kc.kubeContext, steps)
        def context = ctx ? "--context ${ctx}" : ''
        def credId = environment.kubeCredentialsId ?: config.stages?.deploy?.kubeCredentialsId
        String output
        withKubeCredentials(credId) {
            output = steps.sh(label: "Deployment revision [${environment.name}]", returnStdout: true,
                script: "kubectl get deployment/${kc.deployment} --namespace ${namespace} ${context} --ignore-not-found -o json")
        }
        return readRevision(output)
    }

    @NonCPS
    private static Map readRevision(String output) {
        if (!output.trim()) return [:]
        def meta = new groovy.json.JsonSlurperClassic().parseText(output).metadata
        [uid: meta.uid, number: meta.annotations?.get('deployment.kubernetes.io/revision') as Integer]
    }

    @Override
    void rollback(Map environment, Map config) {
        def kc        = environment.kustomize ?: [:]
        def namespace = EnvTemplate.resolve(kc.namespace ?: 'default', steps)
        def kubeCtx   = EnvTemplate.resolve(kc.kubeContext, steps)
        def ctxArg    = kubeCtx ? "--context ${kubeCtx}" : ''
        def credId    = environment.kubeCredentialsId ?: config.stages?.deploy?.kubeCredentialsId

        if (!(kc.deployment ==~ /[a-z0-9][a-z0-9.-]*/)) {
            steps.error('Refusing namespace-wide rollback. Set kustomize.deployment.')
        }
        def revisionArg = ''
        if (baseline != null) {
            def current = revision(environment, config)
            if (!baseline.uid || !baseline.number || baseline.uid != current.uid || current.number != baseline.number + 1) {
                steps.error('No single new revision of the original Deployment. Skipping rollback.')
            }
            revisionArg = "--to-revision=${baseline.number}"
        }
        def target = "deployment/${kc.deployment} --namespace ${namespace} ${ctxArg}".trim()
        withKubeCredentials(credId) {
            steps.sh(label: "Kustomize Rollback [${environment.name}]", script:
                "kubectl rollout undo ${target} ${revisionArg}".trim()
            )
            steps.sh(label: "Verify rollback [${environment.name}]", script:
                "kubectl rollout status ${target} --timeout=10m"
            )
        }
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
