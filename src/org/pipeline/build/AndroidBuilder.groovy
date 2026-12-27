package org.pipeline.build

/** Map one Android variant to matching Gradle build and local unit test tasks. */
class AndroidBuilder implements BuildTool, Serializable {
    private final def steps

    AndroidBuilder(steps) {
        this.steps = steps
    }

    @Override
    void build(Map config) {
        run(config, false)
    }

    @Override
    void test(Map config) {
        run(config, true)
    }

    private void run(Map config, boolean testing) {
        def build = config.stages.build
        def android = build.android ?: [:]
        String module = android.module
        String variant = android.variant
        String format = android.format
        if (!(module ==~ /:?[A-Za-z0-9_.-]+(:[A-Za-z0-9_.-]+)*/)) {
            steps.error('android.module must be a Gradle module path such as app or :mobile:app')
        }
        if (!(variant ==~ /[A-Za-z][A-Za-z0-9_]*/)) {
            steps.error('android.variant must be a variant name such as debug or demoRelease')
        }
        if (!(format in ['apk', 'aab'])) {
            steps.error('android.format must be apk or aab')
        }
        String prefix = ':' + module.replaceFirst('^:', '') + ':'
        String suffix = variant.capitalize()
        String task = testing ? "test${suffix}UnitTest" : (format == 'apk' ? "assemble${suffix}" : "bundle${suffix}")
        def gradle = new GradleBuilder(steps)
        def execute = {
            gradle.runGradle(config, testing ? 'Android Unit Test' : 'Android Build', prefix + task)
        }
        if (android.workingDirectory) {
            steps.dir(android.workingDirectory as String) { execute() }
        } else {
            execute()
        }
    }
}
