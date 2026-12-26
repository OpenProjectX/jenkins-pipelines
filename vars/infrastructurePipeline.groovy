// Dedicated credential-free validation job. Never invoke deployStage here.
def call() {
    node {
        stage('OpenTofu validation') {
            sh(label: 'Offline checks', script: '''#!/usr/bin/env bash
set -euo pipefail
for key in AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN AWS_WEB_IDENTITY_TOKEN_FILE ACTIONS_ID_TOKEN_REQUEST_TOKEN; do
    if [[ -n ${!key:-} ]]; then
        echo "Run validation without cloud or OIDC credentials" >&2
        exit 1
    fi
done
export AWS_EC2_METADATA_DISABLED=true TF_IN_AUTOMATION=true TF_INPUT=0
tofu version
make check
''')
        }
    }
}
