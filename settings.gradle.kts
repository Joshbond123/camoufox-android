pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // Maven Central mirror on a separate hostname: repo.maven.apache.org
        // intermittently returns 429 (rate limit) on GitHub runners; repo1 has
        // the same content under a different rate bucket.
        maven(url = "https://repo1.maven.org/maven2/")
        mavenCentral()
        // Google-hosted mirror of Maven Central: different rate bucket, so
        // when repo1 + repo.maven.apache.org both return 429 (seen on GH runners)
        // resolution still succeeds — the CI fetch-tor.sh fallback uses the
        // same host.
        maven(url = "https://maven-central.storage-download.googleapis.com/maven2/")
        maven(url = "https://maven.mozilla.org/maven2/")
    }
}

rootProject.name = "camoufox-android"
include(":app")
