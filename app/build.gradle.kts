import com.google.gms.googleservices.GoogleServicesPlugin.MissingGoogleServicesStrategy

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.secrets)
  alias(libs.plugins.google.services)
}

android {
  namespace = "com.example"
  compileSdk { version = release(36) { minorApiLevel = 1 } }
  // The NDK cargo-ndk builds libnamao_mdm.so with (28.2.13676358, same as
  // upstream Mister Download Manager's Android build).
  ndkVersion = "28.2.13676358"
  // youtubedl-android opens libpython.zip.so by file path under
  // nativeLibraryDir; with AGP's default (extractNativeLibs=false) the file
  // never lands on disk and YoutubeDL.init fails ENOENT (verified on device).
  // Legacy packaging extracts all .so files, which that runtime requires.
  packaging {
    jniLibs {
      useLegacyPackaging = true
    }
    resources {
      excludes += listOf(
        "/META-INF/{AL2.0,LGPL2.1}",
        "META-INF/*.kotlin_module",
        "META-INF/LICENSE*",
        "META-INF/NOTICE*",
        "DebugProbesKt.bin",
        "kotlin-tooling-metadata.json",
      )
    }
  }

  androidResources {
    localeFilters += listOf("en", "bn")
  }

  defaultConfig {
    applicationId = "com.alaminnna.namao.dlmgrx"
    minSdk = 24
    targetSdk = 36
    versionCode = 1
    versionName = "1.0"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // Do not remove or modify these signingConfigs. They are necessary for building, installing,
  // and updating Android apps in AI Studio.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    create("debugConfig") {
      storeFile = file("${rootDir}/debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
  }

  // ABI splits: the relocated payload (Python/yt-dlp/Rust per ABI) dominated
  // the universal APK. Ship per-ABI APKs (arm64 phones + x86_64 emulator);
  // the AAB carries the same split set plus density/language splits.
  splits {
    abi {
      isEnable = true
      reset()
      include("arm64-v8a", "x86_64")
      isUniversalApk = false
    }
  }

  flavorDimensions += "runtime"
  productFlavors {
    create("lite") {
      dimension = "runtime"
      versionNameSuffix = "-lite"
    }
    create("full") {
      dimension = "runtime"
      versionNameSuffix = "-full"
    }
  }

  val buildingBundle = gradle.startParameter.taskNames.any { it.contains("bundle", ignoreCase = true) }
  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      // Enable resource shrinking for APK builds; disable only when building AAB
      // where AGP conflicts with ABI splits.
      isShrinkResources = !buildingBundle
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Do not remove or modify this signingConfig assignment. It is necessary for Android apps in
      // AI Studio.
      signingConfig = signingConfigs.getByName("debugConfig")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions { unitTests { isIncludeAndroidResources = true } }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// Configure the Secrets Gradle Plugin to use .env and .env.example files
// to match the convention used in Web projects.
secrets {
  propertiesFileName = ".env"
  defaultPropertiesFileName = ".env.example"
  ignoreList.add("FIREBASE_APPCHECK_DEBUG_TOKEN")
}

googleServices { missingGoogleServicesStrategy = MissingGoogleServicesStrategy.WARN }

// Native mdm-engine build (opt-in): `-Pmdm.native=true` runs
// scripts/build-mdm-android.ps1 before Android resources are processed,
// producing app/src/main/jniLibs/<abi>/libnamao_mdm.so (git-ignored build
// artifacts; without them the app falls back to the Kotlin engine port).
if (findProperty("mdm.native") == "true") {
  val buildMdmNative = tasks.register<Exec>("buildMdmNative") {
    description = "Builds libnamao_mdm.so (vendored mdm-engine) with cargo-ndk"
    group = "build"
    workingDir = rootDir
    commandLine(
      "powershell", "-NoProfile", "-ExecutionPolicy", "Bypass",
      "-File", "scripts/build-mdm-android.ps1",
    )
    inputs.dir(file("${rootDir}/native"))
    outputs.dir(file("${projectDir}/src/main/jniLibs"))
  }
  tasks.named("preBuild") { dependsOn(buildMdmNative) }
}

// Some unused dependencies are commented out below instead of being removed.
// This makes it easy to add them back in the future if needed.
dependencies {
  implementation(platform(libs.androidx.compose.bom))
  // implementation(platform(libs.firebase.bom))
  // implementation(libs.accompanist.permissions)
  implementation(libs.androidx.activity.compose)
  implementation(libs.androidx.browser)
  // yt-dlp-based extraction & optional default downloader (full flavor only).
  // Lite flavor omits the 16.8 MB Python/yt-dlp payload to stay <10 MB.
  "fullImplementation"(libs.youtubedl.android)
  // NOTE: youtubedl-android:ffmpeg intentionally NOT included — measured
  // 132 MB compressed across ABIs for a fallback merge path MediaMuxer
  // covers. Extraction (--dump-single-json) needs no ffmpeg binary.
  // rustls-platform-verifier's Android component: libnamao_mdm.so (the vendored
  // mdm-engine) calls init_with_env() with the app Context through this class.
  // Version matches rustls-platform-verifier-android in native/Cargo.lock.
  implementation("org.rustls:rustls-platform-verifier:0.2.0")
  // implementation(libs.androidx.camera.camera2)
  // implementation(libs.androidx.camera.core)
  // implementation(libs.androidx.camera.lifecycle)
  // implementation(libs.androidx.camera.view)
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material.icons.extended)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.coil.compose)
  // implementation(libs.converter.moshi)
  // implementation(libs.firebase.ai)
  // Uncomment to use Firestore:
  // implementation(libs.firebase.firestore)

  // Uncomment ALL FOUR of the following dependencies together to use Firebase Auth and Google
  // Sign-In via Credential Manager:
  // implementation(libs.firebase.auth)
  // implementation(libs.androidx.credentials)
  // implementation(libs.androidx.credentials.play.services)
  // implementation(libs.googleid)
  // implementation(libs.firebase.appcheck.recaptcha)
  // implementation(libs.firebase.appcheck.debug)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.logging.interceptor)
  implementation(libs.moshi.kotlin)
  implementation(libs.okhttp)
  // implementation(libs.play.services.location)
  // implementation(libs.retrofit)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
  "ksp"(libs.moshi.kotlin.codegen)
}
