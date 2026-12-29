import groovy.json.JsonSlurperClassic

def runCase(Map options = [:]) {
    def actions = []
    def logs = []
    def policy = [enabled:true, manual:true, automatic:true, onFailure:true, timeoutMinutes:4]
    def target = [name:'prod', tool:'ansible', branches:['main'], rollback:policy,
                  ansible:[playbook:'deploy.yml'], kustomize:[deployment:'app']] + (options.target ?: [:])
    def config = [stages:[deploy:[environments:options.duplicate ? [target,target] : [target]]]]
    def environment = [BRANCH_NAME:'main'] + (options.env ?: [:])
    def state = [:]
    def failure = new IOException('deploy failed')
    def api = [
        env:environment, echo:{ logs << it.toString() }, error:{ throw new IllegalArgumentException(it.toString()) },
        timeout:{ args, body -> actions << "timeout ${args.time}".toString(); body() },
        libraryResource:{ 'playbook' },
        withEnv:{ vars, body ->
            state.vars = new JsonSlurperClassic().parseText(vars.first().split('=',2)[1]).extraVars
            body()
        },
        sh:{ args ->
            def cmd = args.script.toString()
            if (cmd == 'playbook') cmd = state.vars.rollback == 'true' ? 'restore' : 'deploy'
            actions << cmd
            if (args.returnStdout) return options.responses.remove(0)
            if (cmd == 'deploy' || cmd.startsWith('helm upgrade') || cmd.startsWith('kubectl apply')) {
                if (options.abort) throw new InterruptedException()
                if (!options.success) throw failure
            } else if (options.recoveryFails) throw new IOException('restore failed')
        }
    ]
    def stage = new deployStage()
    stage.binding = new Binding(api)
    Exception caught
    try {
        if (options.containsKey('manual')) stage.rollback(config, options.manual)
        else stage.call(config)
    } catch (Exception ex) {
        caught = ex
    }
    if (options.invalid) assert caught instanceof IllegalArgumentException : caught
    else if (options.abort) assert caught instanceof InterruptedException
    else if (options.recoveryFails) {
        assert caught.message == 'restore failed'
        assert logs.any { it.startsWith('[Rollback] FAILED') }
    } else if (options.success || options.manual) assert !caught : caught
    else assert caught.is(failure) : caught
    actions
}

assert runCase() == ['deploy','timeout 4','restore']
assert runCase(success:true) == ['deploy']
assert runCase(abort:true) == ['deploy']
assert runCase(recoveryFails:true) == ['deploy','timeout 4','restore']
assert runCase(manual:'prod') == ['timeout 4','restore']
assert runCase(target:[tool:'vm']) == ['deploy','timeout 4','restore']
for (policy in [null, [:], [enabled:true,automatic:true,onFailure:false], [enabled:false,automatic:true]]) {
    assert runCase(target:[rollback:policy]) == ['deploy']
}
for (opts in [[manual:''], [manual:null], [manual:'other'], [manual:'prod', duplicate:true],
              [manual:'prod',env:[BRANCH_NAME:'topic']], [manual:'prod',env:[CHANGE_ID:'12']],
              [env:[GITHUB_EVENT_NAME:'pull_request_target']],
              [manual:'prod',target:[rollback:[enabled:true]]], [target:[rollback:[automatic:'false']]],
              [target:[rollback:[timeoutMinutes:0]]], [target:[tool:'kustomize',kustomize:[:]]],
              [target:[tool:'terraform']], [target:[tool:'opentofu']], [target:[tool:'helmfile']]]) {
    assert runCase(opts + [invalid:true]) == []
}
def deployed = '[{"name":"prod","revision":"5","status":"deployed"}]'
def failed = '[{"name":"prod","revision":"6","status":"failed"}]'
assert runCase(target:[tool:'helm'],responses:[deployed,failed]).last().startsWith('helm rollback prod 5 --wait')
assert runCase(manual:'prod',target:[tool:'helm']).last().startsWith('helm rollback prod 0 --wait')
for (pair in [[deployed,deployed], ['[]',failed], [deployed,failed.replace('6','7')]]) {
    assert !runCase(target:[tool:'helm'],responses:pair,invalid:true).any { it.startsWith('helm rollback') }
}
def before = '{"metadata":{"uid":"abc","annotations":{"deployment.kubernetes.io/revision":"3"}}}'
def after = before.replace('3','4')
def actions = runCase(target:[tool:'kustomize'],responses:[before,after])
assert actions[-2] == 'kubectl rollout undo deployment/app --namespace default --to-revision=3'
assert actions.last().startsWith('kubectl rollout status deployment/app ')
for (row in [before,after.replace('abc','other'),'']) {
    assert !runCase(target:[tool:'kustomize'],responses:[before,row],invalid:true).any { it.contains('rollout undo') }
}
println 'Deployment rollback policy, recovery, interruption and revision checks passed'

// Exercise the manual CI route separately from deployment dispatch.
def events = []
def ci = new ciPipeline()
ci.binding = new Binding([
    env:[:], currentBuild:[:], fileExists:{ false }, echo:{}, checkoutStage:{ events << 'checkout' },
    node:{ label, body -> body() }, withEnv:{ values,body -> body() },
    stage:{ name,body -> events << name; body() },
    deployStage:[rollback:{ config,name -> events << name }]
])
ci.call(runtime:'standalone',rollbackEnvironment:'prod',overrides:[stages:[deploy:[enabled:true]]])
assert events == ['Checkout','checkout','Rollback','prod']
println 'Rollback-only CI entry point passed'
