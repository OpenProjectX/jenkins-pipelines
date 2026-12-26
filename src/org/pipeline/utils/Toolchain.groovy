package org.pipeline.utils

/** Select a pod container, a preinstalled tool, or a Jenkins installation. */
class Toolchain implements Serializable {
    static boolean isStandalone(def steps) {
        steps.env.PIPELINE_RUNTIME in ['standalone', 'github-actions']
    }

    static boolean isKubernetesAgent(def steps) {
        !isStandalone(steps) && steps.env.KUBERNETES_SERVICE_HOST
    }

    static boolean useContainer(def steps, Map config) {
        containerName(config) && isKubernetesAgent(steps)
    }

    static String containerName(Map config) {
        config.stages?.build?.container
    }

    static void withJdk(def steps, Map config, String version, Closure body) {
        withTool(steps, config, 'JAVA', version, body)
    }

    static void withNode(def steps, Map config, String version, Closure body) {
        withTool(steps, config, 'NODE', version, body)
    }

    private static void withTool(def steps, Map config, String kind, String version, Closure body) {
        if (useContainer(steps, config)) {
            steps.container(containerName(config)) { body() }
        } else if (!version) {
            body()
        } else if (isStandalone(steps) || isKubernetesAgent(steps)) {
            withInstalledTool(steps, kind, version.tokenize('.')[0], body)
        } else if (kind == 'JAVA') {
            def home = steps.tool(name: "jdk-${version}", type: 'jdk')
            steps.withEnv(["JAVA_HOME=${home}", "PATH+JDK=${home}/bin"]) { body() }
        } else {
            steps.nodejs(nodeJSInstallationName: "NodeJS-${version}") { body() }
        }
    }

    private static void withInstalledTool(def steps, String kind, String major, Closure body) {
        def home = steps.env["${kind}${major}_HOME"]
        if (!home && isStandalone(steps)) {
            home = steps.env["${kind}_HOME_${major}_X64"] ?: steps.env["${kind}_HOME_${major}_ARM64"]
        }
        def vars = home ? ["PATH+${kind}=${home}/bin"] : []
        if (home && kind == 'JAVA') vars.add("JAVA_HOME=${home}")
        steps.withEnv(vars) {
            if (isStandalone(steps)) verifyVersion(steps, kind, major)
            body()
        }
    }

    private static void verifyVersion(def steps, String kind, String major) {
        String command = kind == 'JAVA' ? 'java -version 2>&1' : 'node --version'
        String actual = steps.sh(script: command, returnStdout: true).trim()
        String installed = kind == 'JAVA' ? actual.tokenize('"')[1] : actual.replaceFirst('^v', '')
        if (installed?.replaceFirst(/^1\./, '')?.tokenize('.')?.first() != major) {
            steps.error("Expected ${kind} ${major}, found ${actual}. Set ${kind}${major}_HOME on the runner.")
        }
    }
}
