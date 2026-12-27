package org.pipeline.build

import org.pipeline.utils.Toolchain

/** Execute repository-owned commands with the usual stage credentials and reporting. */
class ShellBuilder implements BuildTool, Serializable {
    private final def steps

    ShellBuilder(steps) {
        this.steps = steps
    }

    @Override
    void build(Map config) {
        run(config, config.stages.build.shell ?: [:], 'Build')
    }

    @Override
    void test(Map config) {
        def tests = config.stages.'unit-test'?.shell
        if (!tests) {
            steps.echo('[Shell] No unit-test.shell.command configured, skipping')
            return
        }
        run(config, tests, 'Unit Test')
    }

    private void run(Map config, Map options, String label) {
        if (!(options.command instanceof String) || !options.command.trim()) {
            steps.error("Shell ${label} requires a non-empty shell.command")
        }
        def defaults = config.stages.build.shell ?: [:]
        def directory = options.workingDirectory ?: defaults.workingDirectory
        def environment = (defaults.env ?: [:]) + (options.env ?: [:])
        def vars = environment.collect { key, value ->
            if (!(key ==~ /[A-Za-z_][A-Za-z0-9_]*/)) {
                steps.error("Invalid shell environment variable name: ${key}")
            }
            "${key}=${value}".toString()
        }
        def execute = {
            steps.withEnv(vars) {
                steps.sh(label: "Shell ${label}", script: options.command)
            }
        }
        def inDirectory = {
            if (directory) {
                steps.dir(directory as String) { execute() }
            } else {
                execute()
            }
        }
        if (Toolchain.useContainer(steps, config)) {
            steps.container(Toolchain.containerName(config)) { inDirectory() }
        } else {
            inDirectory()
        }
    }
}
