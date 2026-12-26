import org.pipeline.deploy.AnsibleDeployer

// Real ansible-playbook, localhost only. Stand in for Jenkins credential bindings.
def temp = new File(args[0])
def key = new File(temp, 'test-key')
def playbook = new File(temp, 'play book;false.yml')
playbook.text = '''
- hosts: all
  connection: local
  gather_facts: false
  tasks:
    - ansible.builtin.assert:
        that:
          - inventory_hostname == 'localhost'
          - artifact_version == '1.2.3'
          - url == 'release/1.2.3'
          - rollback | default(false) | bool == (expected == 'rollback')
          - api_key == "test $value ' secret"
          - artifact_token == 'release-secret'
          - user == 'test-user'
          - password == 'test-password'
          - keystore == '/example/cert.p12'
          - store_pass == 'example-password'
          - expected != 'fail'
      no_log: true
'''
def env = [:]
def steps = [
    env: [RELEASE_VERSION:'1.2.3'],
    echo: { message -> },
    error: { message -> throw new IllegalArgumentException(message) },
    libraryResource: { path -> new File('resources', path).text },
    withEnv: { values, body ->
        env.clear()
        values.each { value ->
            def pair = value.split('=', 2)
            env[pair[0]] = pair[1]
        }
        body()
    },
    string: { spec -> [(spec.variable): "test \$value ' secret"] },
    usernamePassword: { spec ->
        [(spec.usernameVariable): 'test-user',
         (spec.passwordVariable): spec.credentialsId == 'release' ? 'release-secret' : 'test-password']
    },
    certificate: { spec ->
        [(spec.keystoreVariable): '/example/cert.p12', (spec.passwordVariable): 'example-password']
    },
    sshUserPrivateKey: { spec ->
        [(spec.keyFileVariable): key.path, (spec.usernameVariable): 'example',
         (spec.passphraseVariable): 'test-passphrase']
    },
    withCredentials: { bindings, body ->
        assert !env.PIPELINE_ANSIBLE_OPTIONS.contains('release-secret')
        bindings.each { binding -> env.putAll(binding) }
        body()
    },
    sh: { options ->
        assert !options.script.contains('release-secret')
        def process = new ProcessBuilder('python3', '-c', options.script).redirectErrorStream(true)
        env.each { k, v -> process.environment().put(k.toString(), v.toString()) }
        process.environment().put('TMPDIR', temp.absolutePath)
        def child = process.start()
        def output = child.inputStream.text
        assert !output.contains('release-secret')
        assert !temp.list().any { it.startsWith('pipeline-ansible-') }
        if (child.waitFor() != 0) throw new IOException(output)
        assert output.contains('PLAY RECAP')
    }
]
def deployer = new AnsibleDeployer(steps)
def ac = [
    playbook: playbook.absolutePath, inventory: 'localhost,other,', limit: 'localhost',
    credentialsId: 'ssh', tokenCredentialsId: 'release',
    extraVars: [url:'release/${RELEASE_VERSION}', expected:'deploy'],
    secretVars: [api_key:'api'],
    credentialVars: [
        [id:'login', kind:'usernamePassword', usernameVar:'user', passwordVar:'password'],
        [id:'cert', kind:'certificate', keystoreVar:'keystore', passwordVar:'store_pass']
    ]
]
deployer.deploy([ansible:ac], [:])
ac.extraVars.expected = 'rollback'
deployer.rollback([ansible:ac], [:])
ac.extraVars.expected = 'fail'
try {
    deployer.deploy([ansible:ac], [:])
    assert false
} catch (IOException expected) {
    assert expected.message.contains('FAILED')
}
println 'Ansible CLI deployment, rollback and failure tests passed'
