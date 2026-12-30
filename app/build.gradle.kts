plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.hwalux.launcher"
    compileSdk = 36
    sourceSets { getByName("main") { assets.srcDir("src/depth/assets") } }

    defaultConfig {
        applicationId = "com.hwalux.launcher"
        minSdk = 33 // RuntimeShader / AGSL
        targetSdk = 36
        versionCode = 237
        versionName = "2.0.2-rc1"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// Profundidad del bloqueo (tools/build-apk-win.sh usa los mismos archivos: app/libs y app/src/depth).
dependencies { implementation("com.google.ai.edge.litert:litert:1.4.2") }

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
