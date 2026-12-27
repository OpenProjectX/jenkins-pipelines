#!/usr/bin/env bash
# Create a minimal Android application in a disposable checkout.
set -euo pipefail
[[ ! -e gradlew && ! -e settings.gradle && ! -e app && ! -e .jenkins/workflows/ci.yaml ]] || exit 1
if ! command -v gradle >/dev/null; then
    dist=$(mktemp -d)
    curl -fsSL --retry 3 https://services.gradle.org/distributions/gradle-9.3.1-bin.zip -o "$dist/gradle.zip"
    echo "b266d5ff6b90eada6dc3b20cb090e3731302e553a27c5d3e4df1f0d76beaff06  $dist/gradle.zip" | sha256sum -c -
    unzip -q "$dist/gradle.zip" -d "$dist"
    export PATH="$dist/gradle-9.3.1/bin:$PATH"
fi
echo "rootProject.name = 'android-smoke'" > settings.gradle
gradle wrapper --gradle-version 9.3.1 --distribution-type bin --gradle-distribution-sha256-sum b266d5ff6b90eada6dc3b20cb090e3731302e553a27c5d3e4df1f0d76beaff06
mkdir -p app/src/main app/src/test/java .jenkins/workflows
cat > settings.gradle <<'GRADLE'
pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositories { google(); mavenCentral() } }
rootProject.name = 'android-smoke'
include ':app'
GRADLE
cat > app/build.gradle <<'GRADLE'
plugins { id 'com.android.application' version '9.1.1' }
android {
    namespace = 'org.example.smoke'
    compileSdk = 36
    defaultConfig { minSdk = 24; versionCode = 1 }
}
dependencies { testImplementation 'junit:junit:4.13.2' }
GRADLE
echo '<manifest><application /></manifest>' > app/src/main/AndroidManifest.xml
cat > app/src/test/java/SmokeTest.java <<'JAVA'
public class SmokeTest {
    @org.junit.Test public void testRuntime() {
        org.junit.Assert.assertEquals("17", System.getProperty("java.specification.version"));
    }
}
JAVA
printf 'stages:\n  build:\n    tool: android\n' > .jenkins/workflows/ci.yaml
