@Library('jenkins-pipelines') _
node {
    def config = [stages: [
        build: [tool: 'helm', helm: [charts: ['charts/web', 'charts/worker'], appVersion: '${IMAGE_TAG}']],
        release: [formal: [tags: ['v*'], imageTag: 'build-17'],
                  publish: [provider: 'github', helm: [enabled: true, repositoryIndex: true]]],
        deploy: [environments: [[name: 'local', tool: 'helmfile', helmfile: [command: 'template']]]]
    ]]
    sh 'tests/helm-fixture.sh'
    withEnv(['TAG_NAME=v1.2.3']) {
        releaseStage(config)
        assert env.RELEASE_TYPE == 'formal'
        assert env.RELEASE_VERSION == '1.2.3'
        buildStage(config)
        unitTestStage(config)
        deployStage(config)
        sh '''
            helm show chart dist/helm/web-1.2.3.tgz | grep 'appVersion: build-17'
            helm show chart dist/helm/worker-1.2.3.tgz | grep 'version: 1.2.3'
            mkdir -p older
            helm package charts/web -d older
            helm repo index older --url https://example.org/old
        '''
        withEnv(["PATH+MOCK=${pwd()}/test-bin", 'GH_TOKEN=fixture', 'GIT_URL=https://github.com/example/charts']) {
            sh 'test "$(command -v gh)" -ef test-bin/gh && test "$(command -v curl)" -ef test-bin/curl'
            publishRelease(config)
            sh 'cp older/index.yaml previous.yaml'
            publishRelease(config)
        }
        sh '''
            grep '^release create .*--verify-tag.*web-1.2.3.tgz.*worker-1.2.3.tgz' gh.log
            grep '^release upload .*--clobber' gh.log
            ! grep stale gh.log
            grep 'https://example.org/old/web-0.1.0.tgz' dist/helm-pages/index.yaml
            grep 'https://github.com/example/charts/releases/download/v1.2.3/worker-1.2.3.tgz' dist/helm-pages/index.yaml
        '''
    }
}
