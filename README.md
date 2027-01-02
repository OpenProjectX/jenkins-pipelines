# jenkins-pipelines

A [Jenkins Shared Library](https://www.jenkins.io/doc/book/pipeline/shared-libraries/) that provides a reusable, YAML-configured CI/CD pipeline for downstream repositories. Consuming repos get a full pipeline — checkout, build, unit test, scan, deploy, integration test, PR gate — from a two-line `Jenkinsfile`, and configure each stage declaratively in a workflow file, similar to GitHub Actions.

## Quick start

**1. Register the library** in Jenkins under *Manage Jenkins → System → Global Pipeline Libraries* with the name `jenkins-pipelines`, pointing at this repository.

**2. Add a `Jenkinsfile`** to your repo:

```groovy
@Library('jenkins-pipelines') _
ciPipeline()
```

**3. (Optional) Add a workflow file** at `.jenkins/workflows/ci.yaml` to override defaults. Every field is optional — with no file at all, the pipeline runs with sensible Gradle defaults (build + unit test + PR gate). See [`.jenkins/workflows/example.yaml`](.jenkins/workflows/example.yaml) for a fully annotated example.

```yaml
name: my-service

stages:
  build:
    tool: gradle
    gradle:
      tasks: "clean build -x test"
      jdkVersion: "17"
  scan:
    sonar:
      enabled: true
      projectKey: my-service
  deploy:
    enabled: true
    environments:
      - name: dev
        branches: ["develop", "feature/*"]
        tool: helm
        helm:
          chart: ./charts/my-service
          namespace: dev
```

### Runtime overrides

`ciPipeline()` accepts parameters that take precedence over the YAML file:

```groovy
ciPipeline(
    agent: 'gradle-long-running',         // pod-template/node label; without it, runs on any available node
    workflowFile: 'custom.yaml',          // file under .jenkins/workflows/ (default: ci.yaml)
    overrides: [stages: [deploy: [enabled: false]]]  // deep-merged over the loaded config
)
```

The agent label can **only** be set here, not in the workflow YAML — the YAML lives in the repo, so it can only be read after a node is allocated and the workspace checked out. On a Kubernetes-cloud Jenkins the label must match a pod template label, or the build will queue forever.

## GitHub Actions and standalone runs

The same `.jenkins/workflows/ci.yaml` works on a Linux runner with Git and Java 21. On a cache miss the action extracts a digest-pinned Jenkinsfile Runner distribution from GHCR using Docker. A cache hit skips Docker and plugin downloads. Jenkins runs as the current user on the host, with the runner's filesystem, tools, network access and environment. Use isolated runners for untrusted code. The temporary Jenkins home has no access to your persistent Jenkins credentials by default.

### Call the reusable workflow

Add this to the consuming repository's `.github/workflows/ci.yml`. Private repositories must allow the caller to use the shared workflow and action.

```yaml
name: CI
on: [push, pull_request]
permissions:
  contents: read
jobs:
  ci:
    uses: OpenProjectX/jenkins-pipelines/.github/workflows/ci.yml@master
    with:
      runs-on: ubuntu-latest
      artifacts: |
        **/build/libs/*.jar
        **/build/test-results/**/*.xml
```

All inputs are optional. The workflow checks out the caller, invokes the action on `master`, and uploads the specified workspace paths even after test failures. Use the action directly to pin the shared library to a specific commit, configure secrets, or add setup and caching steps. Jenkins artifact archives and test history are temporary. Use GitHub artifact upload for anything you want to keep.

### Call the action as one step

```yaml
steps:
  - uses: actions/checkout@v4
    with:
      persist-credentials: false
  - uses: OpenProjectX/jenkins-pipelines@master
    with:
      jenkinsfile: Jenkinsfile
      # jfr-home: /data/Git/jenkinsfile-runner
```

Both interfaces accept `jenkinsfile` and `jfr-home`. Omit `jenkinsfile` to generate a two-line entry point calling `ciPipeline()`. Supply it to reuse a custom Jenkinsfile. A temporary Git repository registers the action's copy of the shared library as `jenkins-pipelines` on a local branch named `master`. The launcher enables local Git checkout only for that process. Use `@Library('jenkins-pipelines') _` in the entry point.

### Cache and extra Jenkins plugins

The action and reusable workflow enable GitHub Actions caching by default. The first job saves the runner, Jenkins core, every bundled plugin archive and any additional plugins **before** running the pipeline. Each run expands plugins into a private temporary directory. The cache excludes the checkout, Jenkins home, credentials, job configuration, expanded plugin directories and build outputs.

The cache key includes runner OS, CPU architecture, the extraction script (including the image digest), and the exact contents of the optional plugin file. Changing a pin creates a new cache entry. GitHub's normal repository and branch cache scopes apply. Cache eviction simply causes another extraction. Set `cache: false` to bypass restore and save. The composite action exposes `steps.<id>.outputs.cache-hit` as `true` or `false`.

Set `with.galaxy-requirements: deploy/requirements.yml` on the action to run
`ansible-galaxy install -r` before Jenkins starts. Use a single YAML file with
`roles` and/or `collections`, pin remote dependencies, and keep secrets and private
content out of caches accessible to pull requests. The action exports isolated
`ANSIBLE_ROLES_PATH` and `ANSIBLE_COLLECTIONS_PATH` to Jenkins and subsequent steps.
The cache varies by requirements content, installer, Ansible core version, OS and
architecture. Check `steps.<id>.outputs.galaxy-cache-hit`. Use `cache: false` for
local sources or mutable references. Omit the input to skip Galaxy entirely.

To enable the Jenkins `ansiblePlaybook` step, add a file named `.jenkins/plugins.txt` to the **calling repository** with these pins from [the tested example](runner/ansible-plugins.txt).

```text
job-dsl:1.93
ansible:635.v34b_48e979c86
```

Pass the path to the action or to the reusable workflow.

```yaml
- uses: OpenProjectX/jenkins-pipelines@master
  with:
    plugins-file: .jenkins/plugins.txt
```

Use one `plugin-id:version` per line. Blank lines and full-line comments are allowed. The bundled Jenkins Plugin Manager resolves required dependencies against the image's Jenkins version with `--latest false`. A requested upgrade replaces the bundled version of that plugin. Here Job DSL is already present, so Ansible needs it upgraded to 1.93. A startup check catches load failures before saving the extended cache. Review pins when updating the image. Jenkins plugins execute code, so use trusted plugin lists and keep credentials out of the file.

The shared Ansible deployer still calls the host's `ansible-playbook` CLI. The Jenkins plugin is optional and also needs Ansible on the runner. To prepare a reusable directory outside GitHub Actions, run the following once with Java 21, Docker and unzip available.

```bash
JFR_PLUGINS_FILE=.jenkins/plugins.txt /data/Git/jenkins-pipelines/runner/prepare.sh /path/to/empty/jfr
export JFR_HOME=/path/to/empty/jfr
/data/Git/jenkins-pipelines/runner/run.sh
```

A prebuilt `jfr-home` uses its own plugins and bypasses Actions caching. Omit `plugins-file` when using it.

### Run locally or on a self-hosted runner

Build the optional local Jenkinsfile Runner checkout once using Maven and JDK 21. Point `jfr-home` or `JFR_HOME` at that directory to bypass Docker extraction. Alternatively, supply an extracted distribution with `app/bin/jenkinsfile-runner`, `app/jenkins` and `plugins`.

```bash
export JAVA_HOME="$HOME/.jdks/temurin-21.0.9"
export JAVA17_HOME="$HOME/.jdks/temurin-17.0.17"
export PATH="$JAVA_HOME/bin:$PATH"
export JFR_HOME=/data/Git/jenkinsfile-runner
(cd "$JFR_HOME" && mvn -B -ntp -DskipTests package)

# From the checked-out application repository
/data/Git/jenkins-pipelines/runner/run.sh
```

### Runtime behavior

| Runtime | Workspace and agent | Tools and job lifecycle |
|---|---|---|
| `jenkins` (default for existing callers) | Optional agent label, Jenkins checkout and cleanup | Jenkins job properties, ANSI color, PR notifications, pod containers or Jenkins-managed tools |
| `standalone` (local launcher) | Existing working tree, built-in executor, outputs retained | Host tools, no Jenkins job properties or PR notifications |
| `github-actions` (action) | Same as standalone | Maps GitHub run, branch, tag and PR metadata, sets `GIT_COMMIT` from HEAD, uses the Actions job status |

- `ciPipeline(runtime: 'standalone')` overrides `PIPELINE_RUNTIME`. Use `skipCheckout: true` for an existing checkout on Jenkins. Set it to `false` on standalone only when providing a real SCM. The launcher's default SCM contains only its entry point.
- Standalone runs ignore Jenkins agent labels and pod containers, even on Kubernetes-hosted runners. For Java and Node, set `JAVA17_HOME` or `NODE22_HOME`, use runner variables such as `JAVA_HOME_17_X64`, or have the requested major version available on PATH. The default Gradle build requires JDK 17 and `./gradlew`. Install any other CLIs your stages use.
- GitHub PR runs skip the library's Publish and Deploy stages. Build scripts can still execute arbitrary commands. Keep privileged credentials out of untrusted builds.
- For trusted jobs, pass an absolute `PIPELINE_CASC` path as an action environment variable to add Jenkins Configuration as Code settings, such as credential IDs backed by explicitly passed secrets. Optional plugin-dependent stages such as SonarQube require a distribution with the corresponding plugins and configuration. A SonarQube webhook gate needs a reachable Jenkins instance.
- Run `tests/run.sh` with `GROOVY_JAR` pointing to Groovy All 2.4.21. The test workflow also exercises the action with a small Java compilation and JUnit XML fixture.

## Pipeline stages

Stages run in this order. Each is driven by its section under `stages:` in the workflow YAML.

| Stage | Enabled by default | What it does |
|---|---|---|
| Checkout | yes | `checkout scm`, optional submodules / Git LFS, prints commit info |
| Release | no | Classifies the build as `snapshot` or `formal` and exports `RELEASE_TYPE`, `RELEASE_VERSION`, `IMAGE_TAG`, `BRANCH_SLUG`, and `SHORT_SHA` |
| Build | yes | Builds with the configured tool (`gradle` \| `maven` \| `nodejs` \| `docker` \| `android` \| `shell` \| `helm`), optionally archives artifacts |
| Unit Test | yes | Runs tests with the same tool, always publishes JUnit results |
| Scan | no | SonarQube analysis (with quality-gate wait) and/or Trivy image scan; runs both in parallel when both are enabled |
| Deploy | no | Deploys to every environment whose `branches` patterns match the current branch, via `helm`, `helmfile`, `kustomize`, `ansible` (VMs), `terraform`, or `opentofu` |
| Integration Test | no | Runs an arbitrary shell command with a timeout, publishes JUnit results |
| PR Gate | yes (PR builds only) | Reports build status back to GitHub or Bitbucket; final status is always sent, even on failure |

Notes on stage semantics:

- Most stages are opt-out (`enabled: false` to skip); **Trivy, deploy, and integration-test are opt-in** (`enabled: true` to run).
- The PR Gate only runs when `env.CHANGE_ID` is set, i.e. on multibranch PR builds.
- Deploy branch patterns support globs: `*` matches within a path segment, `**` matches across segments (e.g. `feature/*`, `release/**`).
- Environment variables like `${IMAGE_TAG}` / `${RELEASE_VERSION}` in Docker tags, Docker build args/labels, Helm values, and Kustomize paths are resolved from the Jenkins environment at runtime.

## Configuration

Configuration is resolved in three layers, later layers winning via deep merge:

1. **Library defaults** — `PipelineConfig.DEFAULTS` (mirrored in [`resources/default-workflow.yaml`](resources/default-workflow.yaml))
2. **Repo workflow file** — `.jenkins/workflows/ci.yaml` in the consuming repo
3. **Runtime `overrides`** — the map passed to `ciPipeline()`

### Top-level options

```yaml
name: my-service          # display name (default: jenkins-pipeline)
options:
  timeout: 60             # whole-pipeline timeout, minutes
  abortPreviousBuilds: false  # cancel older builds of the same branch/PR
  buildsToKeep: 20
  artifactsToKeep: 5
```

### Build tools

Set `stages.build.tool` and configure the matching block:

```yaml
build:
  tool: gradle            # gradle | maven | nodejs | docker | android | shell | helm
  # container: jdk17      # legacy k8s sidecar only; omit for the all-in-one jnlp agent
  prePull:                # docker pull into the agent daemon before the build
    - ghcr.io/openprojectx/dockerhub/library/eclipse-temurin:17-jdk
  gradle:
    tasks: "clean build -x test"
    jdkVersion: "17"      # k8s all-in-one: JAVA17_HOME; classic: Jenkins JDK tool "jdk-17"
    gradleOpts: "-Xmx2g"
    proxy:                # optional override; auto-detected from agent env by default
      host: 192.168.0.89
      port: 10809
      noProxy: "localhost,127.0.0.1,.svc.cluster.local"
  maven:
    goals: "clean package -DskipTests"  # runs ./mvnw when present, otherwise mvn
    mavenOpts: "-Xmx2g"
    profiles: ["ci"]
    settingsId: my-settings   # Config File Provider file id
  nodejs:
    nodeVersion: "22"     # k8s all-in-one: NODE22_HOME; classic: NodeJS installation "NodeJS-22"
    packageManager: npm   # npm | yarn
    buildScript: build
  docker:
    context: "."
    dockerfile: Dockerfile
    image: ghcr.io/openprojectx/my-service
    tag: "${IMAGE_TAG}"   # default: IMAGE_TAG, then BUILD_NUMBER, then latest
    buildKit: true        # enables Dockerfile RUN --mount=type=cache
    push: true
    registry:
      url: ghcr.io
      credentialsId: ghcr-token  # Jenkins username/password credential id
    buildArgs:
      PYTHON_VERSION: "3.12"
    labels:
      org.opencontainers.image.source: "${GIT_URL}"
  archiveArtifacts: "**/build/libs/*.jar"
```

Unit-test commands are configured separately under `stages.unit-test.<tool>` (`gradle.tasks`, `maven.goals`, `nodejs.testScript`, `docker.command`). Docker builds skip unit tests unless `unit-test.docker.command` is set.

`build.prePull` runs `docker pull` on the listed images before the build — required when the build expects images to already exist in the agent's daemon (e.g. a Quarkus Jib build with a `docker://` base image, where Jib inspects but never pulls), and useful to warm the agent's docker-graph cache in general.

### Package and release Helm charts

Use `tool: helm` to build one or more charts. For example, configure
`.jenkins/workflows/ci.yaml` as follows.

```yaml
stages:
  build:
    tool: helm
    helm:
      charts: [charts/web, charts/worker]
  release:
    enabled: true
    formal:
      branches: []
      tags: ["v*"]
    publish:
      provider: github
      helm:
        enabled: true
        repositoryIndex: true
```

Each chart runs through `helm dependency build`, `helm lint` and `helm package`.
The unit test stage renders each resulting archive with `helm template`.
Keep dependency locks in source control and configure private chart repositories
on the runner before invoking the action. Packages go to `dist/helm/`. Only the
packages produced in this build are added to the explicit `publish.artifacts`
list. Disable the release stage for a packaging-only job.

A tag such as `v1.2.3` sets both chart version and appVersion to `1.2.3`.
Without a release version the builder preserves Chart.yaml. Override
`build.helm.version` or `build.helm.appVersion` independently, e.g.
`appVersion: "${IMAGE_TAG}"`. An empty override keeps that Chart.yaml field.
Formal branch builds without a version use `0.0.<build>-g<short-sha>` for Helm.
Leave `formal.branches` empty for tag-only publication as in this example.

On GitHub, pass `helm: true` to the action or shared CI workflow for the
checksum-pinned Helm, Helmfile and helm-diff tools on Linux x64 and arm64.
They share a dedicated cache keyed by architecture and installer contents.
Set `cache: false` to skip caching. For local or managed Jenkins jobs install
the tools on PATH and provide the GitHub username/password credential.

For trusted release tags use a separate caller workflow:

```yaml
name: Release charts
on:
  push:
    tags: ['v*']
jobs:
  release:
    permissions:
      contents: write
      pages: write
      id-token: write
    uses: OpenProjectX/jenkins-pipelines/.github/workflows/helm-release.yml@master
    with:
      pages: true
```

The release job provides the caller's GitHub token as `GH_TOKEN` to the pipeline.
Protect release tags and only run trusted code with write permissions. Ordinary
shared CI stays read-only. For release assets alone, omit `pages: true`,
`repositoryIndex: true` and the Pages and ID token permissions.

**Pages publishes a dedicated chart repository and replaces the site.** Use a
public repository with GitHub Actions selected as its Pages source, and allow
release tags in the `github-pages` environment. The publisher merges the prior
index from `https://OWNER.github.io/REPO/index.yaml` and writes
`dist/helm-pages/index.yaml` with GitHub Release download URLs. For a custom
domain set `release.publish.helm.repositoryUrl` to the HTTPS site root. A 404
starts a fresh index. Other download failures stop publication. The Pages job
uploads only the generated index. Publish one release at a time.

### Android applications

For a standard Android app with a Gradle wrapper at the repository root, the entire `.jenkins/workflows/ci.yaml` can be:

```yaml
stages:
  build:
    tool: android
```

This runs `./gradlew :app:assembleDebug` and `./gradlew :app:testDebugUnitTest` with JDK 17.
The agent needs the Android SDK and the platform required by the project. The project
owns SDK versions, dependencies and signing. The unit test stage collects Gradle JUnit XML.
Device tests require a separate emulator or device.

For a flavored release bundle in a subdirectory, override only the relevant settings.

```yaml
stages:
  build:
    tool: android
    android:
      workingDirectory: mobile   # directory containing gradlew
      module: app                # nested paths such as :client:app also work
      variant: demoRelease       # default debug
      format: aab                # apk (assemble) or aab (bundle)
    gradle:
      jdkVersion: "17"
    archiveArtifacts: "mobile/app/build/outputs/bundle/**/*.aab"
```

This selects `:app:bundleDemoRelease` and `:app:testDemoReleaseUnitTest`.
Set `stages.unit-test.enabled: false` to skip local tests. Gradle options and proxy
settings use the existing `build.gradle` block. For GitHub downloads, set the reusable
workflow's `artifacts` input to the desired workspace-relative glob, such as
`app/build/outputs/apk/debug/*.apk`. A standalone Jenkins archive is temporary.

### Custom builds

Use `tool: shell` for a project script, a Makefile or any toolchain available on
the agent. For example, a Go project can use:

```yaml
stages:
  build:
    tool: shell
    shell:
      workingDirectory: service
      env:
        CGO_ENABLED: "0"
      command: |
        mkdir -p dist
        go build -o dist/server ./cmd/server
    archiveArtifacts: "service/dist/server"
  unit-test:
    shell:
      command: go test ./...
```

Only `build.shell.command` is required. It can be a single line such as
`./ci/build.sh`. The optional test command inherits the build directory and
environment, with per-test overrides. Each command runs in a separate Jenkins
`sh` step. Use a shebang for Bash-specific scripts. A failing command fails
its stage. Use stage credentials for secrets and keep archive and test report
patterns relative to the workspace root.

### Injecting credentials

Any Jenkins credential can be exported as masked environment variables for the build stage (works with every tool) via `stages.build.credentials`. The credential must exist in Jenkins — global domain for all jobs, or a folder domain to restrict it to jobs in that folder:

```yaml
build:
  credentials:
    - credentialsId: npm-token        # Secret text        -> $NPM_TOKEN
      envVar: NPM_TOKEN
    - credentialsId: harbor-login     # Username/password  -> $REG_USER / $REG_PASS
      usernameVar: REG_USER
      passwordVar: REG_PASS
    - credentialsId: signing-key      # Secret file        -> $SIGNING_KEY (file path)
      variable: SIGNING_KEY
```

Reference the variables in tool commands, e.g. `gradle: { tasks: "build -Puser=$REG_USER -Ppassword=$REG_PASS" }` or `nodejs: { buildScript: "build --token=$NPM_TOKEN" }`. Values are masked in build logs. The unit-test stage inherits the build list; set `stages.unit-test.credentials` to use a different (or additional) set. For Docker `RUN --mount=type=secret` builds, use the secret-file binding and pass the path as a build arg.

### Release Metadata

The optional `release` stage runs before build/deploy and creates consistent SDLC metadata for downstream stages:

```yaml
release:
  enabled: true
  defaultType: snapshot
  snapshot:
    branches: ["feature/*", "sandbox/*", "develop"]
    version: "0.0.0-${BRANCH_SLUG}.${BUILD_NUMBER}.${SHORT_SHA}"
    imageTag: "${RELEASE_VERSION}"
  formal:
    branches: ["main", "master"]
    tags: ["v*"]
    version: "${TAG_NAME}"
    imageTag: "${RELEASE_VERSION}"
```

It exports:

| Variable | Example | Meaning |
|---|---|---|
| `RELEASE_TYPE` | `snapshot` / `formal` | Branch/tag classification |
| `RELEASE_VERSION` | `0.0.0-feature-auth.42.abc123` / `1.2.3` | Artifact/chart version |
| `IMAGE_TAG` | same as `RELEASE_VERSION` by default | Docker image tag used by Docker builds and Helm deploys |
| `BRANCH_SLUG` | `feature-auth` | DNS/tag-safe branch name |
| `SHORT_SHA` | `abc123def456` | 12-character Git SHA |

Formal tag builds normalize a leading `v`, so `v1.2.3` becomes `RELEASE_VERSION=1.2.3`. If a formal branch build has no `TAG_NAME`, the fallback version is `${BUILD_NUMBER}.${SHORT_SHA}`; for production releases, prefer tag-triggered builds or override `formal.version` from your own version file/tool.

**Publishing artifacts.** `stages.release.publish` uploads artifacts to the release registry — the source of truth for VM deployments — on **formal builds only** (a Publish stage runs after Unit Test). GitHub Releases is the built-in provider; branch builds auto-create a `v<RELEASE_VERSION>` tag and publish as a prerelease, tag builds publish a full release. Requires the `gh` CLI (the recommended agent image has it):

```yaml
release:
  publish:
    provider: github
    credentialsId: github          # username/password credential (PAT)
    artifacts: ["dist/rlist-linux-amd64"]
```

**Docker image export.** `build.docker.export` copies files out of the built image into the workspace — the exported bytes are exactly what was pushed to the registry, so artifacts can't drift from the tested image:

```yaml
build:
  docker:
    export:
      - from: /usr/local/bin/rlist
        to: dist/rlist-linux-amd64
```

Docker and deploy configs can consume these values directly:

```yaml
build:
  tool: docker
  docker:
    image: ghcr.io/openprojectx/my-service
    tag: "${IMAGE_TAG}"
    push: true

deploy:
  enabled: true
  environments:
    - name: dev
      branches: ["feature/*", "sandbox/*", "develop"]
      tool: helm
      helm:
        release: "my-service-${BRANCH_SLUG}"
        namespace: dev
        set:
          image.tag: "${IMAGE_TAG}"
    - name: prod
      branches: ["main", "master"]
      tool: helm
      helm:
        release: my-service
        namespace: prod
        set:
          image.tag: "${IMAGE_TAG}"
        extraArgs: "--atomic --wait --timeout 10m"
```

**Docker builds.** The Docker build tool runs `docker build` with BuildKit enabled by default, tags the image from `docker.tags` or `docker.image` + `docker.tag`, and optionally pushes every tag when `push: true`. Registry credentials are Jenkins-local: put only the `credentialsId` in YAML, never the token itself.

```yaml
build:
  tool: docker
  docker:
    image: ghcr.io/openprojectx/python-api
    tag: "${IMAGE_TAG}"
    push: true
    registry:
      url: ghcr.io
      credentialsId: ghcr-token
unit-test:
  enabled: false   # or set docker.command and reports.junit when the image emits JUnit XML
  docker:
    command: "docker run --rm ghcr.io/openprojectx/python-api:${IMAGE_TAG} pytest"
```

For Python/Node dependency cache during Docker builds, use BuildKit cache mounts in the Dockerfile. Use `sharing=locked` for caches that may be written by concurrent builds:

```dockerfile
# syntax=docker/dockerfile:1.7

RUN --mount=type=cache,target=/root/.cache/pip,sharing=locked \
    pip install -r requirements.txt

RUN --mount=type=cache,target=/root/.npm,sharing=locked \
    npm ci
```

**BuildKit cache contract.** The pipeline passes `--build-arg CACHE_NAMESPACE=<repo-slug>` (from `JOB_BASE_NAME`, override with `docker.cacheNamespace`) on every docker build, and layer/build caches persist on the agent's docker-graph PVC across pod replacements. Combine the two for per-language caches:

- **Package-manager caches are content-addressed — keep them global** (no namespace, `sharing=shared`): cargo `/usr/local/cargo/registry` + `/usr/local/cargo/git`, go `/go/pkg/mod` + `/root/.cache/go-build`, pip `/root/.cache/pip`, uv `/root/.cache/uv`, npm `/root/.npm`, bun `/root/.bun/install/cache`, maven `/root/.m2`, gradle `/root/.gradle`.
- **Artifact caches are project state — scope them per repo** with the namespace and `sharing=locked`: cargo `target/` is the classic case (BuildKit keys cache mounts by `target=` path across *all* builds on the daemon, so two repos mounting the same path would corrupt/serialize each other). Per-repo but **not** per-branch: cargo fingerprints artifacts against source state, so cross-branch reuse is correct and warm.

```dockerfile
ARG CACHE_NAMESPACE=default
RUN --mount=type=cache,id=${CACHE_NAMESPACE}-cargo-registry,target=/usr/local/cargo/registry \
    --mount=type=cache,id=${CACHE_NAMESPACE}-cargo-git,target=/usr/local/cargo/git \
    --mount=type=cache,id=${CACHE_NAMESPACE}-cargo-target,target=/app/target,sharing=locked \
    cargo build --release && cargo test
```

Rust/Go/Python services need nothing beyond this pattern: build (and test) inside the Dockerfile with `tool: docker`, and skip a native builder entirely.

On the recommended Kubernetes agent, `/var/lib/docker` is backed by the Jenkins agent Docker-cache PVC, so pulled images and BuildKit cache data survive agent pod replacement.

**Test reports.** `reports.junit` on the `unit-test` / `integration-test` stages must point at JUnit **XML result files** (e.g. `**/build/test-results/**/*.xml`) — pointing it at HTML report folders breaks the parser. To keep the browsable HTML reports on the build page, set `archiveArtifacts` on the test stage (same Ant-glob semantics as the build stage; folders need a trailing `/**`):

```yaml
unit-test:
  reports:
    junit: "**/build/test-results/**/*.xml"
  archiveArtifacts: "**/build/reports/tests/**"
  archiveTar: true    # bundle matches into unit-test-reports.tar.gz (string overrides the name)
```

Both the junit recording and the archiving run in a `finally` block, so reports are captured even when tests fail — which is exactly when you want them. HTML report trees are hundreds of small files and each archived file is stored individually on the controller; `archiveTar` bundles everything matching the glob into a single `<stage>-reports.tar.gz` first, which archives far faster.

**Gradle daemon reuse.** Jenkins' ProcessTreeKiller kills every process spawned by a build when its `node` block ends — including the Gradle and Kotlin daemons, which defeats daemon reuse on long-running agents. The library therefore launches Gradle with `JENKINS_NODE_COOKIE=dontKillMe`, exempting those daemons from the kill. Subsequent builds on the same agent pod connect to the warm daemon (`Connecting to Daemon` in the log with `--info`) instead of paying startup + JIT warmup each time.

**HTTP proxy.** Plain `http_proxy`/`no_proxy` env vars are ignored by the JVM, so the library translates proxy settings into JVM flags (`-Dhttp(s).proxyHost/Port`, `-Dhttp.nonProxyHosts`) for build, unit-test, and Sonar steps. Gradle runs in two JVMs, so the flags are delivered on two channels: via the `GRADLE_OPTS` env var for the wrapper/launcher JVM (which downloads the Gradle distribution and ignores CLI `-D` args), and as CLI `-D` properties for the daemon JVM (which resolves dependencies). By default the library reads the standard `HTTP(S)_PROXY` / `NO_PROXY` env vars on the agent (set cluster-wide, e.g. in the pod template), so no per-repo config is needed; a `gradle.proxy` block overrides the env. `NO_PROXY` entries are converted (`,` → `|`, leading `.` → `*.`); CIDR ranges are dropped since the JVM cannot express them.

Note that `gradle.gradleOpts` is likewise passed via `GRADLE_OPTS` (JVM options like `-Xmx2g` are not valid Gradle CLI arguments).

**Kubernetes vs classic agents.** The preferred Kubernetes setup is an all-in-one inbound agent image on the pod template's `jnlp` container, for example `ghcr.io/openprojectx/jenkins-build-agent:latest`. With that setup, omit `build.container`; build, unit-test, and Sonar steps run in the agent container, `jdkVersion: "17"` selects `JAVA17_HOME` when the image provides it, and `nodeVersion: "22"` selects `NODE22_HOME`. `build.container` is still supported for older pod templates that use per-tool sidecars such as `jdk17`. On a classic agent, `container` is ignored and the library falls back to Jenkins tool installations: `jdkVersion: "17"` → JDK tool `jdk-17`, `nodeVersion: "22"` → NodeJS installation `NodeJS-22`.

### Scanning

```yaml
scan:
  sonar:
    enabled: true
    serverName: SonarQube       # Jenkins SonarQube server name
    projectKey: my-service      # default: JOB_BASE_NAME
    qualityGateWait: true       # fail the build if the quality gate fails
    timeout: 5                  # quality-gate wait, minutes
    extraProperties: "-Dsonar.coverage.exclusions=**/generated/**"
  trivy:
    enabled: true
    image: "registry/my-service:${IMAGE_TAG}"
    severity: "CRITICAL,HIGH"
    exitCode: 1                 # 0 = warn-only
    ignoreFile: .trivyignore
```

Sonar analysis uses the build tool's own plugin for Gradle/Maven and falls back to `sonar-scanner` for anything else. The Trivy report is archived as a build artifact.

### Deployment

Deploy is environment-driven: each entry in `environments` is matched against the current branch, and **all** matching environments are deployed.

```yaml
deploy:
  enabled: true
  kubeCredentialsId: kube-config    # file credential exported as KUBECONFIG (global fallback)
  environments:
    - name: dev
      branches: ["develop", "feature/*"]
      tool: helm                    # helm | kustomize
      kubeCredentialsId: kube-dev   # per-environment override
      helm:
        chart: ./charts/my-service
        release: my-service-dev     # default: environment name
        namespace: dev
        kubeContext: dev-cluster
        values: [values.yaml, values-dev.yaml]
        set:
          image.tag: "${IMAGE_TAG}"
        extraArgs: "--wait --timeout 5m"
    - name: staging
      branches: ["main"]
      tool: kustomize
      kustomize:
        path: ./k8s/overlays/staging
        namespace: staging
        kubeContext: staging-cluster
```

Helm deploys use `helm upgrade --install --create-namespace`; Kustomize uses `kubectl apply -k` followed by `kubectl rollout status`. Both deployers also implement `rollback()`.

### Deployment rollback

Recovery is opt-in for each environment. Enable it only after testing recovery in that application.
Serialize jobs that write to the same release, including separate manual jobs.

```yaml
stages:
  deploy:
    enabled: true
    environments:
      - name: production
        branches: [master]
        tool: ansible
        ansible:
          playbook: deploy.yml
          inventory: inventory.yml
          credentialsId: production-ssh
          hostKeyChecking: true
        rollback:
          enabled: true
          automatic: true
          onFailure: true
          manual: true
          timeoutMinutes: 10
```

Both modes default to off. With automatic recovery enabled, a failed deploy or
health check inside that deploy triggers one recovery attempt in the failing
environment. Set `onFailure: false` to suspend it. The build still fails after
successful recovery. The default recovery timeout is 10 minutes and any outer
pipeline timeout still applies. Interruptions (including Jenkins aborts and
timeouts), later integration tests and failures before deployment do not
trigger automatic recovery. Recovery is unavailable on PR builds.

For a manual run, use an operator-only Jenkins job with the same workflow
and an explicit target. After checkout the job runs only the rollback stage.
Apply your normal deployment permissions and approvals to this job.

```groovy
@Library('jenkins-pipelines') _
ciPipeline(rollbackEnvironment: 'production')
```

For a custom scripted Jenkinsfile inside a checked-out workspace, call
`deployStage.rollback(config, 'production')`. Both paths require exactly one
branch-matching target with `enabled: true` and `manual: true` in its rollback
policy. An empty target fails closed. No job parameters are automatically added.

| Tool | Recovery contract |
| --- | --- |
| Ansible / VM | Reruns the same playbook with `rollback=true`. The playbook must detect whether the failed run switched releases, restore its saved previous version and verify health. Use `rollback \| default(false) \| bool` in Ansible. A manual job may have no `RELEASE_VERSION`. |
| Helm | Captures the deployed revision before upgrade. Automatic recovery requires exactly one newer failed revision. Manual recovery uses Helm revision 0 (previous). Both wait for readiness. Avoid combining with Helm's own automatic rollback. |
| Kustomize | Set `kustomize.deployment` to a single Deployment name. Automatic recovery checks its UID and requires exactly one new revision. Manual recovery undoes the last rollout. Both wait for rollout status. Other resources, including ConfigMaps, stay unchanged. |
| Terraform, OpenTofu, Helmfile | Revert in Git and redeploy. Enabling this policy fails validation before deployment. |

First installs with no previous Helm or Kubernetes revision require manual
intervention on failure. The library does not snapshot databases, restore
application data, change DNS or undo earlier environments.

**Helmfile (multi-release deploys).** For deploys that fan out to several releases, `tool: helmfile` runs one state file (the helmfile CLI ships on the recommended agent image; the optional GitHub Actions `helm: true` setup includes helm-diff). Values are injected with `--state-values-set` and read in the state file as `{{ .Values.image_tag }}`; versioning lives in git, so rollback = revert + redeploy:

```yaml
deploy:
  environments:
    - name: k8s
      branches: ["master", "v*"]
      tool: helmfile
      helmfile:
        file: deploy/helmfile.yaml
        command: apply              # apply|sync|diff|template|destroy
        stateValuesSet:
          image_tag: "${IMAGE_TAG}"
```

The legacy per-release `tool: helm` / `kustomize` entries keep working — prefer helmfile when one deploy unit spans multiple releases.

**OpenTofu.** Set an exact version in the GitHub action or reusable workflow. Omit the input to skip installation. Other agents need `tofu` on PATH.

```yaml
- uses: OpenProjectX/jenkins-pipelines@master
  with:
    opentofu-version: '1.13.13'
```

Configure an environment under `stages.deploy.environments` in `.jenkins/workflows/ci.yaml`.

```yaml
- name: infra
  branches: ["master"]
  tool: opentofu
  opentofu:
    dir: infra
    command: plan
```

The deployer runs `tofu init` followed by the explicit command (`validate`, `plan`, `apply` or `destroy`). The remaining options match Terraform below. Destroy requires `opentofu.autoApprove: true`. The CLI uses a separate cache keyed by version, OS and architecture. Committed `.terraform.lock.hcl` files enable a provider cache keyed by their contents. State, plans and the working directory are excluded. Set `cache: false` to bypass these caches and the runner cache.

**Terraform.** `tool: terraform` runs `init` + the command against a working directory whose state lives in its configured backend (S3, Terraform Cloud, ...). `apply`/`destroy` always run with `-auto-approve` (CI is non-interactive); `destroy` additionally requires `autoApprove: true`. Rollback is git-based (revert + redeploy):

```yaml
deploy:
  environments:
    - name: infra
      branches: ["master", "v*"]
      tool: terraform
      terraform:
        dir: deploy/terraform
        command: apply             # apply|plan|destroy|validate
        vars:                      # -var, ${VAR}-expanded
          image_tag: "${IMAGE_TAG}"
        varFiles: ["prod.tfvars"]
        initArgs: "-backend-config=..."  # optional
```

**VM deployments (Ansible).** Set `tool: ansible` to run `ansible-playbook` directly on the agent. Install Python 3 and Ansible on the runner. The Jenkins Ansible plugin is no longer required. The playbook owns installation, restart and health checks. The library defaults `artifact_version` to `RELEASE_VERSION` and passes `rollback=true` on rollback. Set `artifact_url` explicitly in `extraVars`.

```yaml
deploy:
  environments:
    - name: vm
      branches: ["master", "v*"]
      tool: ansible
      ansible:
        playbook: deploy/ansible/deploy.yml    # lives in the app repo
        inventory: deploy/ansible/inventory/prod.ini
        credentialsId: vm-ssh-key              # Jenkins SSH private key credential
        limit: rlist                           # optional host/group subset
        hostKeyChecking: true                  # provision known_hosts on the runner
        extraVars:
          artifact_url: "https://github.com/org/repo/releases/download/v${RELEASE_VERSION}/app"
        secretVars:                            # Jenkins secret text -> extra var
          cf_api_token: cloudflare-api-token
```

Omit `credentialsId` to use the runner's SSH configuration. With a Jenkins SSH private key credential the CLI receives the key file and username. Encrypted keys also require OpenSSH `ssh-agent` and `ssh-add`. Host key checking remains disabled by default for compatibility. Enable it as shown above with trusted host keys.

`secretVars` maps playbook variable names to Jenkins secret text IDs. For private release downloads, `tokenCredentialsId` maps a username/password credential's password to `artifact_token`. The launcher passes these values through a temporary JSON file with mode `0600` and removes it when the command finishes. The CLI receives only the file path. On Jenkinsfile Runner, configure these credential IDs through `PIPELINE_CASC`.

A credential's *kind* decides how it can be bound, so anything that is not secret
text goes through `credentialVars`:

```yaml
        credentialVars:
          - id: cloudflare-api-key         # Username with password
            kind: usernamePassword
            usernameVar: cf_api_email
            passwordVar: cf_api_key
          - id: cloudflare                 # Certificate (PKCS#12 keystore)
            kind: certificate
            keystoreVar: cf_keystore_path
            passwordVar: cf_keystore_password
          - id: some-token                 # Secret text, long form
            kind: secretText
            var: cf_api_token
```

A certificate credential yields the path to a PKCS#12 keystore Jenkins wrote out,
plus its password; converting that to whatever the service wants (PEM, usually) is
the playbook's job. Jenkins masks the values in the log; the playbook should still
mark the tasks that consume them `no_log: true`.

### PR gate

```yaml
pr-gate:
  enabled: true
  provider: github          # github | bitbucket
  github:
    credentialsId: github-token
    statusContext: ci/jenkins
  bitbucket:
    credentialsId: bitbucket-token
    buildKey: jenkins-ci
```

At the start of a PR build the gate posts a *pending/in-progress* status; in the pipeline's `finally` block it posts the terminal status (`SUCCESS` / `FAILURE` / `ERROR`), so the PR check is updated even when the build fails or aborts.

## Repository layout

```
vars/                        # Pipeline steps (the library's public API)
  ciPipeline.groovy          #   Entry point: orchestrates all stages
  checkoutStage.groovy       #   One step per stage, each takes the merged config
  releaseStage.groovy
  buildStage.groovy
  unitTestStage.groovy
  scanStage.groovy
  deployStage.groovy
  integrationTestStage.groovy
  prGateStage.groovy
src/org/pipeline/
  config/                    # PipelineConfig (defaults) + YamlConfigLoader (load & deep-merge)
  build/                     # BuildTool interface, factory, Gradle, Android, Maven, Node.js, Docker and shell builders
  deploy/                    # Deployer interface, factory, Helm/Kustomize deployers
  scan/                      # SonarScanner, TrivyScanner
  prgate/                    # PrGate interface, factory, GitHub/Bitbucket gates
  utils/Logger.groovy        # ANSI-colored log helper (debug gated on PIPELINE_DEBUG=true)
  utils/EnvTemplate.groovy    # Runtime ${VAR} interpolation for YAML values
  utils/Credentials.groovy    # Generic withCredentials bindings from YAML specs
resources/default-workflow.yaml   # Reference copy of the library defaults
.jenkins/workflows/example.yaml   # Fully annotated example workflow for consumers
Jenkinsfile                  # Runs the library's own validation build
```

### Extending the library

Each pluggable concern follows the same interface + factory pattern; to add a new implementation:

- **Build tool** — implement `org.pipeline.build.BuildTool` (`build`/`test`), register it in `BuildToolFactory`.
- **Deployer** — implement `org.pipeline.deploy.Deployer` (`deploy`/`rollback`), register it in `DeployerFactory`.
- **PR gate provider** — implement `org.pipeline.prgate.PrGate` (`check`/`notify`), register it in `PrGateFactory`.

Then add the corresponding defaults to `PipelineConfig.DEFAULTS` and document the new YAML block in `example.yaml`.

All classes take the pipeline `steps` object in their constructor and must implement `Serializable` (Jenkins CPS requirement). Pure helper methods that use non-serializable iteration should be annotated `@NonCPS`.

## Jenkins requirements

Controller/agent tooling assumed by the stages you enable:

- **Plugins**: Pipeline Utility Steps (`readYaml`), AnsiColor, JUnit, Workspace Cleanup; SonarQube Scanner (`withSonarQubeEnv`), GitHub Notify (`githubNotify`), Bitbucket Build Status Notifier (`bitbucketStatusNotify`), Config File Provider (Maven `settingsId`), NodeJS plugin — each only if the matching feature is used.
- **Agent tools**: `git` (plus `git-lfs` if enabled), Python 3 and `ansible-playbook` for VM deployment, the selected build tool (`./gradlew` wrapper, `./mvnw` or `mvn`, node/npm/yarn/bun, docker), `trivy`, `helm`, `kubectl`, `helmfile` as applicable. For Kubernetes pod agents, the recommended `jnlp` image is `ghcr.io/openprojectx/jenkins-build-agent:latest`.
- **Tool installations**: JDKs named `jdk-<version>` and NodeJS installations named `NodeJS-<version>` when `jdkVersion`/`nodeVersion` are set.
- **Credentials**: secret text / username-password / secret file credentials for build & unit-test env injection; kubeconfig file credentials for deploy; GitHub/Bitbucket tokens for the PR gate.

### OpenTofu validation on GitHub-hosted runners

Use a dedicated workflow with only contents read, checkout with persist-credentials
disabled and a pinned action commit. Set opentofu-version to an exact version and
jenkinsfile to Jenkinsfile. The Jenkinsfile contains two lines.

```groovy
@Library('jenkins-pipelines') _
infrastructurePipeline()
```

The runner uses the existing checkout and invokes make check. Provide that target
in your repository. It should run formatting, backend-disabled validation, mocked
tests and local policy checks. This pipeline never invokes the deploy stage.
Repository code is untrusted. Use ephemeral runners without secrets, cloud identity
or OIDC token permissions. Environment checks are a safeguard, not isolation.
Use a separate trusted workflow for live AWS operations. The legacy deploy stage
can auto-apply and is unsuitable for privileged infrastructure workflows.

On GitHub-hosted Linux x64, set `infrastructure-checks: 'true'` to run Gitleaks
on the checkout and recursive TFLint before Jenkins starts. Both downloads are
pinned by version and verified against SHA-256. This checks the working tree,
not Git history. To reproduce locally, run `runner/check-infrastructure.sh path/to/repository`.

### Application-owned Nginx sites

After checkout, use the repository's `nginx-site` composite action in a
master push or manual master job with contents read permission. Pin the
action revision. Use a dedicated per-site SSH key registered by nginx-vm.
The host fixes the site, domain, upstream and health probes. The action
checks the master SHA and sends the committed file and its SHA-256 over SSH.
Serialize deployments with a site-specific concurrency group.

```yaml
- uses: OpenProjectX/jenkins-pipelines/nginx-site@master
  with:
    host: 77.216.255.229
    site: deploy/host/nginx.conf
    known-hosts: deploy/known_hosts
    ssh-key: ${{ secrets.NGINX_SITE_KEY }}
```
