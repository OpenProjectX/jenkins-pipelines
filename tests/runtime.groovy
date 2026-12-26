import org.pipeline.runtime.PipelineRuntime
import org.pipeline.utils.Toolchain

// Execute the actual entry point against recording Jenkins steps.
def exercise(Map environment, Map arguments, boolean fail = false) {
    def events = []
    def api = [
        env: environment, currentBuild: [:], scm: 'origin',
        node: { label, body -> events << label; body() },
        withEnv: { vars, body ->
            vars.each { pair ->
                def parts = pair.split('=', 2)
                environment[parts[0]] = parts[1]
            }
            body()
        },
        stage: { name, body -> events << name; body() },
        timeout: { options, body -> body() },
        ansiColor: { color, body -> events << color; body() },
        checkout: { scm -> events << scm },
        properties: { options -> events << 'properties' },
        buildDiscarder: { it }, logRotator: { it }, disableConcurrentBuilds: { it },
        cleanWs: { options -> events << 'clean' },
        sh: { options -> assert options.script == 'git rev-parse HEAD'; 'abc123\n' },
        fileExists: { false }, echo: { message -> },
        checkoutStage: {}, buildStage: { if (fail) throw new IOException('failed') },
        unitTestStage: {}, deployStage: {}, publishRelease: {}
    ]
    def pipeline = new GroovyShell(this.class.classLoader, new Binding(api)).parse(new File('vars/ciPipeline.groovy'))
    try {
        pipeline.call(arguments)
        assert !fail
        assert api.currentBuild.result == 'SUCCESS'
    } catch (IOException error) {
        assert fail && api.currentBuild.result == 'FAILURE'
    }
    events
}

assert exercise([:], [agent:'linux']) == ['linux','Checkout','origin','properties','xterm','Build','Unit Test','clean']
assert exercise([:], [:], true).last() == 'clean'
assert exercise([:], [runtime:'standalone', agent:'pod']) == [null,'Checkout','Build','Unit Test']
assert exercise([:], [runtime:'standalone', skipCheckout:false]).contains('origin')
def github = [PIPELINE_RUNTIME:'github-actions', GITHUB_REPOSITORY:'org/repo',
    GITHUB_RUN_ID:'42', GITHUB_RUN_NUMBER:'3', GITHUB_REF_NAME:'main', RELEASE_TYPE:'formal']
def argsMap = [overrides:[stages:[deploy:[enabled:true], release:[publish:[provider:'github']]]]]
def pr = github + [GITHUB_EVENT_NAME:'pull_request', GITHUB_REF:'refs/pull/12/merge',
    GITHUB_HEAD_REF:'feature/one', GITHUB_BASE_REF:'main']
assert exercise(pr, argsMap) == [null,'Checkout','Build','Unit Test']
assert pr.CHANGE_ID == '12' && pr.CHANGE_TARGET == 'main' && pr.BRANCH_NAME == 'feature/one'
assert pr.BUILD_NUMBER == '3' && pr.GIT_COMMIT == 'abc123'
assert pr.BUILD_URL == 'https://github.com/org/repo/actions/runs/42'
assert exercise(github, argsMap).takeRight(2) == ['Publish','Deploy']
assert github.BRANCH_NAME == 'main'
assert !exercise(github, [:], true).contains('clean')
def tag = github + [GITHUB_REF_TYPE:'tag', GITHUB_REF_NAME:'v1']
exercise(tag, [:])
assert tag.TAG_NAME == 'v1' && !tag.BRANCH_NAME

def calls = []
def tools = [
    env: [:], tool: { opts -> calls << opts.name; '/jdk' },
    nodejs: { opts, body -> calls << opts.nodeJSInstallationName; body() },
    container: { name, body -> calls << name; body() },
    withEnv: { vars, body -> calls.addAll(vars); body() },
    sh: { opts -> opts.script.startsWith('java') ? 'openjdk version "17.0.1"' : 'v20.1.0' },
    error: { message -> throw new IllegalArgumentException(message) }
]
def config = [stages:[build:[container:'builder']]]
Toolchain.withJdk(tools, config, '17') {}
Toolchain.withNode(tools, config, '20') {}
assert calls*.toString().containsAll(['jdk-17','NodeJS-20'])
tools.env.KUBERNETES_SERVICE_HOST = 'cluster'
Toolchain.withJdk(tools, config, '17') {}
assert calls.last() == 'builder'
tools.env += [PIPELINE_RUNTIME:'github-actions', JAVA_HOME_17_X64:'/java17', NODE20_HOME:'/node20']
Toolchain.withJdk(tools, config, '17') {}
Toolchain.withNode(tools, config, '20') {}
assert calls*.toString().containsAll(['JAVA_HOME=/java17','PATH+NODE=/node20/bin'])
try {
    Toolchain.withJdk(tools, config, '21') {}
    assert false
} catch (IllegalArgumentException expected) {
    assert expected.message.contains('JAVA21_HOME')
}
println 'Runtime and toolchain tests passed'

def scripts = []
def deploySteps = [echo: { msg -> }, sh: { opts -> scripts << opts.script.toString() },
    error: { msg -> throw new IllegalArgumentException(msg.toString()) }]
def tofu = org.pipeline.deploy.DeployerFactory.create('opentofu', deploySteps)
tofu.deploy([opentofu: [dir:'infra', command:'validate']], [:])
assert scripts == ["tofu -chdir='infra' init -input=false", "tofu -chdir='infra' validate"]
for (options in [[:], [command:'destroy'], [command:'typo']]) {
    try {
        tofu.deploy([opentofu: options], [:])
        assert false
    } catch (IllegalArgumentException expected) {
        assert expected.message.contains('opentofu')
    }
}
assert scripts.size() == 2
org.pipeline.deploy.DeployerFactory.create('terraform', deploySteps).deploy([terraform:[command:'plan']], [:])
assert scripts.last() == "terraform -chdir='.' plan -input=false"
println 'Terraform and OpenTofu dispatch tests passed'

def validation = new infrastructurePipeline()
def jobs = []
validation.metaClass.node = { Closure body -> body() }
validation.metaClass.stage = { String name, Closure body -> body() }
validation.metaClass.sh = { Map args -> jobs << args.script }
validation.call()
assert jobs.size() == 1
assert jobs.first().contains('make check')
assert !jobs.first().contains('apply')
assert jobs.first().contains('ACTIONS_ID_TOKEN_REQUEST_TOKEN')
println 'Infrastructure validation dispatch passed'
