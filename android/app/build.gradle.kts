plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.mhrshadfm.chaostamer"
    compileSdk = 34

    defaultConfig {
        applicationId = "com.mhrshadfm.chaostamer"
        minSdk = 26
        targetSdk = 34
        versionCode = 2
        versionName = "1.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        create("release") {
            val keystorePath = System.getenv("CHAOS_TAMER_KEYSTORE_PATH")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "keystore/chaos-tamer-release.jks"
            val rawKeystoreFile = File(keystorePath)
            val appRelativeFile = file(keystorePath)
            val repoRootRelativeFile = rootProject.projectDir.parentFile?.resolve(keystorePath)
            val normalizedRelPath = keystorePath.replace('\\', '/').removePrefix("./")
            storeFile = when {
                rawKeystoreFile.isAbsolute -> rawKeystoreFile
                appRelativeFile.exists() -> appRelativeFile
                repoRootRelativeFile != null && repoRootRelativeFile.exists() -> repoRootRelativeFile
                normalizedRelPath.startsWith("android/") && repoRootRelativeFile != null -> repoRootRelativeFile
                else -> appRelativeFile
            }
            storePassword = System.getenv("CHAOS_TAMER_KEYSTORE_PASSWORD")
                ?.takeIf { it.isNotBlank() }
                ?: "chaostamer-android-release"
            keyAlias = System.getenv("CHAOS_TAMER_KEY_ALIAS")
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: "chaostamer"
            keyPassword = System.getenv("CHAOS_TAMER_KEY_PASSWORD")
                ?.takeIf { it.isNotBlank() }
                ?: storePassword
            enableV1Signing = true
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    testOptions {
        unitTests {
            isReturnDefaultValues = true
        }
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity-ktx:1.9.1")
    implementation("androidx.webkit:webkit:1.11.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// A plain Gradle build without the synced web bundle produced an APK that crashed on launch
// (MainActivity reads assets/panel/content.js). Fail the build early with a clear message instead.
val verifyPanelAssets by tasks.registering {
    val contentScript = layout.projectDirectory.file("src/main/assets/panel/content.js").asFile
    val panelHtml = layout.projectDirectory.file("src/main/assets/panel/sidepanel.html").asFile
    doLast {
        if (!contentScript.isFile || !panelHtml.isFile) {
            throw GradleException(
                "Missing Chaos Tamer web assets in app/src/main/assets/panel/. " +
                    "Run `npm run build:android` (or `npm run build && npm run sync:android`) from the repo root first.",
            )
        }
    }
}
tasks.named("preBuild") { dependsOn(verifyPanelAssets) }
