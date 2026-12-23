plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.ksp)
}

val runMinifiedCompat = providers.gradleProperty("kladde.minifiedCompat").orNull == "true"
val offlineSpeechFixtures = providers.gradleProperty("kladde.offlineSpeechFixtures")
val k48BenchmarkRole = providers.gradleProperty("kladde.k48BenchmarkRole").orNull?.also { role ->
    require(role == "trunk" || role == "head") { "K48 benchmark role must be trunk or head" }
    val home = providers.environmentVariable("ANDROID_USER_HOME").orNull?.let { file(it).canonicalFile }
    require(home?.isDirectory == true && home.name.startsWith("kladde-k48-android-home.")) {
        "Set ANDROID_USER_HOME to an isolated kladde-k48-android-home. directory for K48"
    }
}

android {
    namespace = "com.kladde.app"
    compileSdk = 37
    buildToolsVersion = libs.versions.androidBuildTools.get()

    defaultConfig {
        applicationId = "com.kladde.app"
        minSdk = 37
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = if (runMinifiedCompat) {
            "com.kladde.app.compat.CompatRunner"
        } else {
            "androidx.test.runner.AndroidJUnitRunner"
        }
    }

    androidResources {
        localeFilters += listOf("en", "de", "es")
    }

    testBuildType = if (runMinifiedCompat) "compat" else "debug"

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
        if (k48BenchmarkRole != null) {
            create("benchmark") {
                initWith(getByName("release"))
                applicationIdSuffix = ".k48bench.$k48BenchmarkRole"
                isDebuggable = false
                signingConfig = signingConfigs.getByName("debug")
                matchingFallbacks += "release"
            }
        }
        create("compat") {
            initWith(getByName("release"))
            applicationIdSuffix = ".compat"
            signingConfig = signingConfigs.getByName("debug")
            matchingFallbacks += "release"
            proguardFile("src/compat/keep-fixture.pro")
        }
    }

    sourceSets.named("androidTest") {
        if (!runMinifiedCompat) {
            kotlin.directories.add("src/compat/java")
            assets.directories.add("schemas")
            offlineSpeechFixtures.orNull?.let { directory ->
                val fixtureRoot = file(directory)
                require(fixtureRoot.resolve("vosk-proof").isDirectory) { "Missing opt-in Vosk proof asset directory" }
                kotlin.directories.add("src/offlineSpeechProof/java")
                assets.directories.add(fixtureRoot.absolutePath)
            }
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    compileOptions {
        val jdk = JavaVersion.toVersion(libs.versions.jdk.get())
        sourceCompatibility = jdk
        targetCompatibility = jdk
    }

    packaging {
        resources {
            excludes += "META-INF/versions/**/OSGI-INF/MANIFEST.MF"
            merges += listOf("META-INF/DEPENDENCIES", "META-INF/LICENSE*", "META-INF/NOTICE*")
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = false
            all {
                it.systemProperty("kladde.projectRoot", rootProject.projectDir.absolutePath)
            }
        }
    }

    lint {
        warningsAsErrors = true
        abortOnError = true
        checkReleaseBuilds = true
        baseline = file("lint-baseline.xml")
    }
}

ksp {
    arg("room.schemaLocation", "$projectDir/schemas")
    arg("room.generateKotlin", "true")
}

kotlin {
    jvmToolchain(libs.versions.jdk.get().toInt())
    compilerOptions {
        allWarningsAsErrors.set(true)
    }
}

composeCompiler {
    stabilityConfigurationFiles.add(layout.projectDirectory.file("compose_compiler_config.conf"))
    if (providers.gradleProperty("kladde.composeReports").orNull == "true") {
        reportsDestination = layout.buildDirectory.dir("compose_compiler")
        metricsDestination = layout.buildDirectory.dir("compose_compiler")
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.glance.appwidget)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.exif)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)

    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    if (!runMinifiedCompat) add("kspAndroidTest", libs.androidx.room.compiler)
    implementation(libs.androidx.sqlite)
    implementation(libs.sqlcipher.android)
    implementation(libs.tink.android)
    implementation(libs.pgpainless.core)
    implementation(libs.vosk.android)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.okhttp)
    implementation(libs.jsoup)

    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)

    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.test.ext.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.espresso.core)
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.room.testing)
    androidTestImplementation(libs.kotlinx.coroutines.test)
}
