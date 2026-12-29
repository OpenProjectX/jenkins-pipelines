package org.pipeline.deploy

class RollbackPolicy {
    static boolean automatic(Map e) {
        e.rollback?.enabled == true && e.rollback.automatic == true && e.rollback.onFailure != false
    }

    static void validate(Map e, boolean manual) {
        def policy = e.rollback == null ? [:] : e.rollback
        if (!(policy instanceof Map)) throw new IllegalArgumentException('rollback must be a map')
        policy.each { key, value ->
            if (key == 'timeoutMinutes') {
                if (!(value instanceof Integer) || value < 1) {
                    throw new IllegalArgumentException('rollback.timeoutMinutes must be a positive integer')
                }
            } else if (!(key in ['enabled','manual','automatic','onFailure']) || !(value instanceof Boolean)) {
                throw new IllegalArgumentException("Invalid rollback option: ${key}")
            }
        }
        if (manual && !(policy.enabled && policy.manual)) {
            throw new IllegalArgumentException("Manual rollback disabled for ${e.name}")
        }
        if (!policy.enabled) return
        def tool = (e.tool ?: 'helm').toLowerCase()
        if (!(tool in ['helm','kustomize','ansible','vm'])) {
            throw new IllegalArgumentException("Rollback unsupported for ${tool}. Revert in Git and redeploy.")
        }
        if (tool == 'kustomize' && !(e.kustomize?.deployment ==~ /[a-z0-9][a-z0-9.-]*/)) {
            throw new IllegalArgumentException('Rollback requires kustomize.deployment with one explicit name')
        }
    }
}
