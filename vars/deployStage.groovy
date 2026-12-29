import org.pipeline.deploy.DeployerFactory
import org.pipeline.deploy.RollbackPolicy
import org.pipeline.runtime.PipelineRuntime

def call(Map config) {
    runTargets(config, false, null)
}

// Explicit entry point so a missing manual target can never fall through to deployment.
def rollback(Map config, String target) {
    if (!target?.trim() || pullRequest() || config.stages?.deploy?.enabled == false) {
        error('Rollback requires a named environment, enabled deployment and a non-PR build')
    }
    runTargets(config, true, target)
}

private void runTargets(Map config, boolean manual, String target) {
    def environments = config.stages?.deploy?.environments ?: []
    def branch = env.BRANCH_NAME ?: env.GIT_BRANCH?.replaceFirst('origin/', '') ?: ''
    def targets = environments.findAll { e ->
        (!manual || e.name == target) && branchMatches(branch, e.branches ?: [])
    }
    if (manual && targets.size() != 1) {
        error("Rollback requires exactly one matching environment for '${target}' on '${branch}'")
    }
    if (!targets) {
        echo("[Deploy] No environment matched branch '${branch}'")
        return
    }

    // Check every selected policy before making any changes.
    targets.each { e ->
        RollbackPolicy.validate(e, manual)
        if (!manual && RollbackPolicy.automatic(e) && pullRequest()) {
            error('Automatic rollback is unavailable in pull requests')
        }
    }
    targets.each { e ->
        def tool = (e.tool ?: 'helm').toLowerCase()
        def deployer = DeployerFactory.create(tool, this)
        echo("[Deploy] environment=${e.name}, tool=${tool}, branch=${branch}")
        if (manual) {
            restore(deployer, e, config)
        } else if (RollbackPolicy.automatic(e)) {
            if (tool in ['helm', 'kustomize']) deployer.captureRevision(e, config)
            try {
                deployer.deploy(e, config)
            } catch (InterruptedException interrupted) {
                throw interrupted
            } catch (Exception failure) {
                echo("[Deploy] Failed for ${e.name}. Attempting recovery once.")
                try {
                    restore(deployer, e, config)
                } catch (InterruptedException interrupted) {
                    throw interrupted
                } catch (Exception recovery) {
                    echo("[Rollback] FAILED for ${e.name}. Check the recovery logs and intervene manually.")
                    throw recovery
                }
                throw failure
            }
        } else {
            deployer.deploy(e, config)
        }
    }
}

private void restore(deployer, Map e, Map config) {
    timeout(time: e.rollback.timeoutMinutes ?: 10, unit: 'MINUTES') {
        echo("[Rollback] Starting ${e.name}")
        deployer.rollback(e, config)
        echo("[Rollback] Completed ${e.name}")
    }
}

private boolean pullRequest() {
    return env.CHANGE_ID || new PipelineRuntime('github-actions').isPullRequest(env)
}

@NonCPS
private boolean branchMatches(String branch, List patterns) {
    if (!patterns) return true
    return patterns.any { p ->
        branch ==~ p.replace('**', '.*').replace('*', '[^/]*')
    }
}
