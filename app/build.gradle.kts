plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "com.codezyu.dayplan"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.codezyu.dayplan"
        minSdk = 26
        targetSdk = 35
        versionCode = 808
        versionName = "0.8.8"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += setOf("arm64-v8a", "x86_64") }
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin { jvmToolchain(17) }

dependencies {
    implementation(project(":band"))
    implementation("androidx.work:work-runtime-ktx:2.10.0")
    implementation(platform("androidx.compose:compose-bom:2025.02.00"))
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.compose.material:material-icons-core")
    implementation("androidx.activity:activity-compose:1.10.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.7")
    implementation("androidx.lifecycle:lifecycle-process:2.8.7")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test.uiautomator:uiautomator:2.3.0")
}

val nativeOut = layout.buildDirectory.dir("generated/native")
val buildNative by
    tasks.registering(Exec::class) {
        workingDir(rootDir)
        inputs.files(
            fileTree("../core/src"),
            fileTree("../core/scheduler/src"),
            fileTree("../core/band/src"),
            file("../core/band/Cargo.toml"),
            file("../core/scheduler/Cargo.toml"),
            file("../core/Cargo.toml"),
            file("../core/Cargo.lock"),
            file("../tools/native.py"),
            file("src/main/assets/knowledge.json"),
        )
        outputs.dir(nativeOut)
        commandLine(
            if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3",
            "tools/native.py",
            nativeOut.get().asFile.absolutePath,
        )
    }

android.sourceSets["main"].jniLibs.srcDir(nativeOut)

tasks.named("preBuild").configure { dependsOn(buildNative) }
