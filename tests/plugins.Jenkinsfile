@Library('jenkins-pipelines') _
node {
    sh 'test -f "$ANSIBLE_ROLES_PATH/nginxinc.nginx/tasks/main.yml"'
    writeFile file: 'plugin-test.yml', text: '''
- hosts: localhost
  connection: local
  gather_facts: false
  tasks:
    - ansible.builtin.debug:
        msg: Jenkins Ansible plugin loaded
'''
    ansiblePlaybook playbook: 'plugin-test.yml', inventory: 'localhost,'
    sh 'tofu version | grep -Fx "OpenTofu v1.13.13"'
    writeFile file: 'infra/main.tf', text: 'output "hello" { value = "OpenTofu" }\n'
    for (command in ['validate', 'plan']) {
        deployStage([stages: [deploy: [environments: [
            [name: 'fixture', tool: 'opentofu', opentofu: [dir: 'infra', command: command]]
        ]]]])
    }
}
