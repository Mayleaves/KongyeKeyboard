plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

// A separate application for native experiments; never replaces the user's IME.
val nativeBatchLab = providers.gradleProperty("nativeBatchLab").orNull == "true"
val bundledNativeBatch = !nativeBatchLab && providers.gradleProperty("nativeBatch").orNull != "false"

android {
    namespace = "com.kongye.keyboard"
    compileSdk = 37

    defaultConfig {
        applicationId = "com.kongye.keyboard"
        if (nativeBatchLab) applicationId = "com.kongye.keyboard.batchlab"
        minSdk = 26
        targetSdk = 36
        versionCode = 100
        versionName = "4.2.16"
        if (nativeBatchLab) versionName = "4.2.16-native-lab"
        testInstrumentationRunner = "com.kongye.keyboard.OfflineResourcesCheck"
        // ML Kit 的识别、翻译带原生库；只要 64 位 ARM，安装包小很多
        ndk { abiFilters += listOf("arm64-v8a", "x86_64") }
    }

    buildTypes {
        debug {
            applicationIdSuffix = ".debug"
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // 本地使用：沿用 debug 签名，生成的 release APK 可直接安装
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
    androidResources {noCompress += "gguf"}
    sourceSets.getByName("main").assets.setSrcDirs(listOf(layout.buildDirectory.dir("lightAssets")))
    if (nativeBatchLab) sourceSets.getByName("androidTest").assets.srcDir(layout.buildDirectory.dir("nativeBatchAssets").get().asFile)
    if (nativeBatchLab) sourceSets.getByName("main").manifest.srcFile(layout.buildDirectory.file("nativeBatchManifest/AndroidManifest.xml").get().asFile)
    if (bundledNativeBatch) {
        sourceSets.getByName("main").jniLibs.srcDir(layout.buildDirectory.dir("generated/nativeBatchJniLibs").get().asFile)
        sourceSets.getByName("main").assets.srcDir(layout.buildDirectory.dir("generated/nativeBatchAssets").get().asFile)
    }
    // Fcitx loads its official addons with dlopen from nativeLibraryDir.
    packaging { jniLibs.useLegacyPackaging = true }
    testBuildType = "release"
    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "x86_64")
            isUniversalApk = true
        }
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation(fileTree("libs") { include("markdown-*.aar", "markdown-*.jar") })
    implementation(files("libs/sherpa-onnx-2.0.1.aar", "libs/fcitx5-0.1.3.aar"))
    implementation(files("libs/jna-5.17.0.aar", "libs/rime-1.17.0.aar"))
    implementation(files("libs/onnxruntime-java-1.28.0.aar"))
    val composeBom = platform("androidx.compose:compose-bom:2026.09.00")
    implementation(composeBom)
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.foundation:foundation")
    implementation("androidx.activity:activity-compose:1.13.0")
    // 2.2.0：显示空叶文档（系统自动填充服务）推送到键盘工具栏的候选
    implementation("androidx.autofill:autofill:1.1.0")
    // Keep existing offline OCR and downloaded digital ink as optional backups.
    implementation("com.google.mlkit:text-recognition-chinese:16.0.1")
    // 翻译：离线翻译模型第一次用时下载
    implementation("com.google.mlkit:translate:17.0.3")
    implementation("com.google.mlkit:language-id:17.0.6")
    implementation("com.google.mlkit:digital-ink-recognition:18.1.0")
}

// Keep the reproducible upstream inputs outside the packaged asset set. The
// essential native decoder and base dictionaries still work on first launch.
val basePinyinAssets by tasks.registering(Zip::class) {
    from(zipTree("src/main/assets/rime-data.zip")) { exclude("*.gram") }
    archiveFileName.set("rime-data.zip")
    destinationDirectory.set(layout.buildDirectory.dir("basePinyin"))
}
val lightAssets by tasks.registering(Sync::class) {
    dependsOn(basePinyinAssets)
    from("src/main/assets") {
        exclude("rime-data.zip", "voice-polish/*.gguf", "voice-streaming/*.onnx", "voice-punctuation/*.onnx")
    }
    from(basePinyinAssets.map { it.archiveFile })
    into(layout.buildDirectory.dir("lightAssets"))
}
val nativeBatchBuild by tasks.registering(Exec::class) {
    workingDir(rootProject.projectDir)
    val ndk=providers.gradleProperty("nativeBatchNdk").orElse("E:/Vibe Coding/Android/Toolchains/android-ndk-r28")
    commandLine(providers.gradleProperty("pythonExecutable").orElse("python").get(),"-X","utf8","tools/native_batch/build.py","--ndk",ndk.get())
    inputs.files(rootProject.file("tools/native_batch/bridge.cpp"),rootProject.file("tools/native_batch/build.py"),rootProject.file("tools/native_batch/runtime-pins.json"),file("libs/fcitx5-0.1.3.aar"))
    inputs.file(file("src/main/AndroidManifest.xml"))
    inputs.files(listOf("fcitx5.zip","libime.zip","fcitx5-chinese-addons.zip").map{rootProject.file("build/native-batch/$it")})
    inputs.property("ndk",ndk.get());inputs.file(file("${ndk.get()}/source.properties"))
    outputs.dirs(layout.buildDirectory.dir("generated/nativeBatchJniLibs"),layout.buildDirectory.dir("generated/nativeBatchAssets"),layout.buildDirectory.dir("nativeBatchAssets"),layout.buildDirectory.dir("nativeBatchManifest"))
}
tasks.named("preBuild").configure { dependsOn(lightAssets);if(bundledNativeBatch||nativeBatchLab)dependsOn(nativeBatchBuild) }
