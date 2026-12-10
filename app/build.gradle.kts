plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "de.steppicrew.stepdeltahelper"
    compileSdk {
        version = release(37) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "de.steppicrew.stepdeltahelper"
        minSdk = 26
        targetSdk = 37
        versionCode = 1
        versionName = "1.0.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    lint {
        abortOnError = true
        checkDependencies = true
    }

    testOptions.unitTests.isReturnDefaultValues = true

    packaging.resources.excludes += setOf("/META-INF/{AL2.0,LGPL2.1}")
}

/**
 * Privacy gate: the helper app must never request INTERNET permission, not even transitively.
 * Note: ACCESS_NETWORK_STATE is intentionally allowed because WorkManager's runtime declares it.
 */
val verifyNoInternetPermission = tasks.register("verifyNoInternetPermission") {
    dependsOn("processDebugManifest")
    val manifests = layout.buildDirectory.dir("intermediates/merged_manifest")
    doLast {
        val manifestFiles = manifests.get().asFile.walkTopDown()
            .filter { it.name == "AndroidManifest.xml" && !it.path.contains("Test") }
            .toList()
        check(manifestFiles.isNotEmpty()) {
            "No merged AndroidManifest.xml found under ${manifests.get().asFile}; cannot verify INTERNET absence"
        }
        val offenders = manifestFiles.filter { file ->
            "android.permission.INTERNET" in file.readText()
        }
        check(offenders.isEmpty()) {
            "android.permission.INTERNET leaked into merged manifest: $offenders"
        }
    }
}

tasks.named("check") {
    dependsOn(verifyNoInternetPermission)
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.graphics)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)

    implementation(libs.core.ktx)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.viewmodel.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.coroutines.android)

    implementation(libs.health.connect)
    implementation(libs.datastore.preferences)
    implementation(libs.work.runtime.ktx)

    debugImplementation(libs.compose.ui.tooling)

    testImplementation(libs.junit)
}
