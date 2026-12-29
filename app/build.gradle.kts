import java.io.File
import java.util.Base64

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.tensei.ytxtube"
    compileSdk = 37
    compileSdkMinor = 0

    defaultConfig {
        applicationId = "com.tensei.ytxtube"
        minSdk = 24
        targetSdk = 36
        versionCode = 2403
        versionName = "2.3.6.48"
    }

    signingConfigs {
        create("release") {
            // Release signing ONLY from CI secrets. No committed keystore,
            // no fallback passwords: build fails clearly if secrets missing.
            val b64 = System.getenv("YTXTUBE_KEYSTORE_BASE64")?.replace(Regex("\\s"), "")
            val ksPass = System.getenv("YTXTUBE_KEYSTORE_PASSWORD")?.trim()
            val alias = System.getenv("YTXTUBE_KEY_ALIAS")?.trim()
            val keyPass = System.getenv("YTXTUBE_KEY_PASSWORD")?.trim()
            // Fail fast at configuration time, naming any missing secret
            // (names only, never values), instead of failing at packaging.
            val missing = listOf(
                "YTXTUBE_KEYSTORE_BASE64" to b64,
                "YTXTUBE_KEYSTORE_PASSWORD" to ksPass,
                "YTXTUBE_KEY_ALIAS" to alias,
                "YTXTUBE_KEY_PASSWORD" to keyPass,
            ).filter { it.second.isNullOrBlank() }.map { it.first }
            if (missing.isNotEmpty() && gradle.startParameter.taskNames.any { it.contains("Release") }) {
                error("Missing signing secrets in CI environment: " + missing.joinToString(", "))
            }
            if (!b64.isNullOrBlank()) {
                val ksFile = File(rootDir, "app/build/signing/release.jks")
                ksFile.parentFile.mkdirs()
                ksFile.writeBytes(Base64.getMimeDecoder().decode(b64))
                storeFile = ksFile
                storePassword = ksPass
                keyAlias = alias
                keyPassword = keyPass
                enableV1Signing = false
                enableV2Signing = true
                enableV3Signing = true
            }
        }
        getByName("debug") {
            enableV1Signing = false
            enableV2Signing = true
            enableV3Signing = true
        }
    }

    buildTypes {
        debug {
            // Side-by-side with the release install while testing fixes.
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17

        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures { compose = true; buildConfig = true }






    dependenciesInfo {
        includeInApk = true
        includeInBundle = true
    }

    packaging {
        jniLibs {
            // Extract native libraries on install. Uncompressed/embedded .so files
            // are the usual cause of "problem parsing the package" on older Samsung
            // Android 7/8 firmware.
            useLegacyPackaging = true
        }
        resources {
            excludes += listOf(
                "META-INF/AL2.0",
                "META-INF/LGPL2.1",
                "META-INF/*.kotlin_module",
                "META-INF/DEPENDENCIES",

                "META-INF/com/android/build/**",
                "META-INF/version-control-info.textproto",
                "META-INF/*.version",


                "google/**",
                "kotlin/**",


                "org/mozilla/javascript/resources/Messages_*.properties",

                "DebugProbesKt.bin",
                "META-INF/**/LICENSE.txt",
                "META-INF/**/LICENSE",
            )
        }
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    val media3 = "1.10.1"

    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")

    implementation(composeBom)
    implementation("androidx.core:core-ktx:1.19.0")
    implementation("androidx.activity:activity-compose:1.13.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.9.4")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.9.4")
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")


    implementation("io.github.kyant0:backdrop:2.0.1")
    implementation("io.github.kyant0:shapes:1.2.1")

    implementation("androidx.media3:media3-exoplayer:$media3")
    implementation("androidx.media3:media3-muxer:$media3")
    implementation("androidx.media3:media3-exoplayer-dash:$media3")
    implementation("androidx.media3:media3-exoplayer-hls:$media3")
    implementation("androidx.media3:media3-datasource-okhttp:$media3")
    implementation("androidx.media3:media3-database:$media3")
    implementation("androidx.media3:media3-session:$media3")
    implementation("androidx.media3:media3-ui-compose:$media3")

    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.26.5")
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("io.coil-kt:coil-compose:2.7.0")
    implementation("com.google.guava:guava:33.3.1-android")


    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

// Surface failing unit tests as CI annotations so the exact test and
// assertion are visible without downloading job logs.
tasks.withType<Test>().configureEach {
    addTestListener(object : org.gradle.api.tasks.testing.TestListener {
        override fun beforeSuite(suite: org.gradle.api.tasks.testing.TestDescriptor) {}
        override fun afterSuite(
            suite: org.gradle.api.tasks.testing.TestDescriptor,
            result: org.gradle.api.tasks.testing.TestResult,
        ) {}
        override fun beforeTest(testDescriptor: org.gradle.api.tasks.testing.TestDescriptor) {}
        override fun afterTest(
            testDescriptor: org.gradle.api.tasks.testing.TestDescriptor,
            result: org.gradle.api.tasks.testing.TestResult,
        ) {
            if (result.resultType == org.gradle.api.tasks.testing.TestResult.ResultType.FAILURE) {
                val msg = result.exception?.toString()?.replace("\n", " | ") ?: "unknown"
                println("::error::FAILED ${testDescriptor.className}.${testDescriptor.name} :: $msg")
            }
        }
    })
}
