pluginManagement {
  repositories {
    google {
      content {
        includeGroupByRegex("com\\.android.*")
        includeGroupByRegex("com\\.google.*")
        includeGroupByRegex("androidx.*")
      }
    }
    mavenCentral()
    gradlePluginPortal()
  }
}

plugins { id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0" }

dependencyResolutionManagement {
  repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
  repositories {
    google()
    mavenCentral()
    // rustls-platform-verifier's Android component (needed at runtime by the
    // vendored mdm-engine's libnamao_mdm.so), from the Maven repository its
    // project publishes on GitHub, and only from there. Same setup upstream
    // Mister Download Manager uses for its Android build.
    exclusiveContent {
      forRepository {
        maven {
          url = uri("https://raw.githubusercontent.com/rustls/rustls-platform-verifier/maven-archive/android-release-support/maven/")
        }
      }
      filter { includeGroup("org.rustls") }
    }
  }
}

rootProject.name = "Namao"

include(":app")
