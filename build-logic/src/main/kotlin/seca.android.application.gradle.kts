import com.android.build.api.dsl.ApplicationExtension
import com.android.build.api.variant.ApplicationAndroidComponentsExtension
import com.seca.buildlogic.VerifyNoProprietaryDependencies

plugins {
    id("com.android.application")
}

extensions.configure<ApplicationExtension> {
    compileSdk = 37
    buildToolsVersion = "36.0.0"
    defaultConfig {
        // Android 12: the first with Material You colours and call-style notifications, and
        // still what many phones run. Newer APIs are checked for and fall back gracefully.
        minSdk = 31
        targetSdk = 36
        // Each app writes its own version: F-Droid reads it from the app build file, not from here.
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.isReturnDefaultValues = true
    }
    dependenciesInfo {
        includeInApk = false
        includeInBundle = false
    }
    androidResources {
        // English by default, and the languages Seca is translated into. Only these ship,
        // including the translations the libraries bring, so no screen ever mixes in a
        // language nobody asked for. A language joins this list once its strings are complete.
        localeFilters += listOf("en", "fr", "es", "pl", "de", "tr", "zh", "fa", "it", "vi")
        // Lists them for Android 13's per-app language setting.
        generateLocaleConfig = true
    }
    // The key the published APKs are signed with. It never enters the repository: its file
    // and passwords come from the maintainer's own ~/.gradle/gradle.properties.
    val releaseStore = providers.gradleProperty("seca.release.storeFile")
    if (releaseStore.isPresent) {
        signingConfigs.create("release") {
            storeFile = file(releaseStore.get())
            storePassword = providers.gradleProperty("seca.release.storePassword").get()
            keyAlias = providers.gradleProperty("seca.release.keyAlias").get()
            keyPassword = providers.gradleProperty("seca.release.keyPassword").get()
        }
    }
    buildTypes {
        getByName("release") {
            // R8 shrinks and optimises the code, and the libraries' baseline profiles get
            // compiled ahead of time: Compose scrolls far more smoothly than in a debug build.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // F-Droid signs releases itself and needs them unsigned: without the release key,
            // nothing signs them. To try a release on one's own phone,
            // -Pseca.signReleaseWithDebugKey signs it with the debug key, the one the debug
            // builds use, so it installs over them and the Seca apps still recognise each other.
            when {
                providers.gradleProperty("seca.signReleaseWithDebugKey").isPresent ->
                    signingConfig = signingConfigs.getByName("debug")
                releaseStore.isPresent -> signingConfig = signingConfigs.getByName("release")
            }
        }
    }
    lint {
        warningsAsErrors = true
        abortOnError = true
        // Pinned versions are the point of a reproducible build; this check
        // would otherwise fire on every dependency the moment a newer one ships.
        disable += setOf("GradleDependency")
    }
}

// The bytecode targets Java 17, but any JDK from 17 up may compile it: a build server that
// brings its own JDK, F-Droid for one, has no reason to install another.
//
// Set on the tasks rather than through the `kotlin { }` block. That block is an accessor Gradle
// generates by applying the plugin to a throwaway project first, and on Windows that probe comes
// back with almost nothing, so the block does not resolve and build-logic will not compile there.
// The tasks are typed, need no accessor, and take the same value.
tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinJvmCompile>().configureEach {
    compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
}

// One check per release variant: it inspects exactly what ships in the APK.
extensions.configure<ApplicationAndroidComponentsExtension> {
    onVariants(selector().withBuildType("release")) { variant ->
        val name = variant.name.replaceFirstChar { it.uppercase() }
        val verify = tasks.register<VerifyNoProprietaryDependencies>(
            "verify${name}NoProprietaryDependencies",
        ) {
            group = "verification"
            description = "Fails if a proprietary Google artifact reaches the $name runtime classpath."
            rootComponent.set(variant.runtimeConfiguration.incoming.resolutionResult.rootComponent)
        }
        tasks.named("check") { dependsOn(verify) }
    }
}
