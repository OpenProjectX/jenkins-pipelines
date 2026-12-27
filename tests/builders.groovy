import org.pipeline.build.BuildToolFactory
import org.pipeline.config.YamlConfigLoader

def calls = []
def api = [
    env: [PIPELINE_RUNTIME: 'github-actions', JAVA_HOME_17_X64: '/jdk'],
    fileExists: { false },
    echo: { msg -> },
    dir: { dir, body -> calls << dir; body() },
    withEnv: { vars, body -> calls.addAll(vars*.toString()); body() },
    sh: { opts ->
        if (opts.returnStdout) return 'openjdk version "17.0.1"'
        calls << opts.script.toString()
    },
    error: { msg -> throw new IllegalArgumentException(msg.toString()) }
]
def load = { build, tests = [:] ->
    new YamlConfigLoader(api).load([overrides: [stages: [build: build, 'unit-test': tests]]])
}
def android = BuildToolFactory.create('android', api)
def config = load([tool: 'android'])
android.build(config)
android.test(config)
assert calls.contains('JAVA_HOME=/jdk')
assert calls.contains('./gradlew :app:assembleDebug')
assert calls.contains('./gradlew :app:testDebugUnitTest')
calls.clear()
config = load([tool: 'android', android: [workingDirectory: 'phone', module: ':mobile:client',
    variant: 'demoRelease', format: 'aab']])
android.build(config)
android.test(config)
assert calls.count('phone') == 2
assert calls.contains('./gradlew :mobile:client:bundleDemoRelease')
assert calls.contains('./gradlew :mobile:client:testDemoReleaseUnitTest')

def shell = BuildToolFactory.create('shell', api)
def command = 'echo "$BUILD_NUMBER"\n./ci/build.sh'
calls.clear()
config = load([tool: 'shell', shell: [command: command, workingDirectory: 'service', env: [A: 1, B: 'x']]],
    [shell: [command: 'go test ./...', env: [B: 'y']]])
shell.build(config)
shell.test(config)
assert calls == ['service', 'A=1', 'B=x', command, 'service', 'A=1', 'B=y', 'go test ./...']
calls.clear()
shell.test(load([tool: 'shell', shell: [command: 'true']]))
assert calls.empty
for (build in [[tool: 'shell'], [tool: 'shell', shell: [command: '  ']],
               [tool: 'android', android: [format: 'zip']],
               [tool: 'android', android: [module: 'app; false']],
               [tool: 'android', android: [variant: 'debug && false']]]) {
    try {
        BuildToolFactory.create(build.tool, api).build(load(build))
        assert false
    } catch (IllegalArgumentException expected) {
        assert expected.message.contains('shell.command') || expected.message.contains('android.')
    }
}
assert calls.empty
println 'Android and shell builder tests passed'
