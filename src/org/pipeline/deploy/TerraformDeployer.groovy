package org.pipeline.deploy

import org.pipeline.utils.EnvTemplate

/**
 * Terraform deployments: init + command against a working directory whose
 * state is managed by its configured backend (S3, Terraform Cloud, ...).
 * The terraform CLI ships on the recommended agent image.
 *
 *   deploy:
 *     environments:
 *       - name: infra
 *         branches: ["master", "v*"]
 *         tool: terraform
 *         terraform:
 *           dir: deploy/terraform        # -chdir target, default: repo root
 *           command: apply               # apply|plan|destroy|validate (default: apply)
 *           vars:                        # -var k=v, ${VAR}-expanded
 *             image_tag: "${IMAGE_TAG}"
 *           varFiles: ["prod.tfvars"]    # -var-file=...
 *           initArgs: "-backend-config=..."   # appended to terraform init
 *           extraArgs: ""                # appended to the main command
 *
 * apply/destroy always run with -auto-approve (CI is non-interactive);
 * destroy additionally requires autoApprove: true as a safety gate.
 * Rollback is git-based: revert the configuration and redeploy — state
 * history remains inspectable via the backend.
 */
class TerraformDeployer implements Deployer, Serializable {
    private final def steps

    private final String tool
    private final String cli

    TerraformDeployer(steps, boolean useTofu = false) {
        this.tool = useTofu ? 'opentofu' : 'terraform'
        this.cli = useTofu ? 'tofu' : 'terraform'
        this.steps = steps
    }

    @Override
    void deploy(Map environment, Map config) {
        run(environment, 'apply')
    }

    @Override
    void rollback(Map environment, Map config) {
        steps.echo("[Deploy] ${tool} rollback: revert the configuration in git and redeploy")
    }

    private void run(Map environment, String defaultCommand) {
        def tc = environment[tool] ?: [:]
        if (tool == 'opentofu' && !tc.command) {
            steps.error('Specify opentofu.command explicitly (validate, plan, apply or destroy)')
        }
        def dir = tc.dir ?: '.'
        def command = (tc.command ?: defaultCommand) as String

        if (tool == 'opentofu' && !(command in ['validate', 'plan', 'apply', 'destroy'])) {
            steps.error("Unsupported ${tool} command: ${command}")
        }
        def initCmd = "${cli} -chdir='${dir}' init -input=false"
        if (tc.initArgs) {
            initCmd += " ${tc.initArgs}"
        }

        def cmdArgs = ["${cli} -chdir='${dir}' ${command}"]
        if (command in ['apply', 'plan', 'destroy']) {
            cmdArgs << '-input=false'
            if (command != 'plan') {
                if (command == 'destroy' && tc.autoApprove != true) {
                    steps.error("${tool} destroy requires ${tool}.autoApprove: true (safety gate)")
                }
                cmdArgs << '-auto-approve'
            }
            EnvTemplate.resolveMap(tc.vars ?: [:], steps).each { k, v ->
                cmdArgs << "-var='${k}=${v}'"
            }
            EnvTemplate.resolveList(tc.varFiles ?: [], steps).each { f ->
                cmdArgs << "-var-file='${f}'"
            }
        }
        if (tc.extraArgs) {
            cmdArgs << (tc.extraArgs as String)
        }

        steps.echo("[Deploy] ${tool} dir=${dir} command=${command}")
        steps.sh(label: "${tool} init [${environment.name}]", script: initCmd)
        steps.sh(label: "${tool} ${command} [${environment.name}]", script: cmdArgs.join(' '))
    }
}
