plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.nexusai.app"
    compileSdk = 35
    buildToolsVersion = "35.0.0"
    ndkVersion = "27.1.12297006"

    defaultConfig {
        applicationId = "com.nexusai.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 81
        versionName = "2.35.10"

        ndk {
            abiFilters += listOf("arm64-v8a", "x86_64")
        }

        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++20", "-O3", "-Wall", "-Wextra")
                arguments += listOf("-DANDROID_STL=c++_static")
            }
        }
    }

    signingConfigs {
        fun signingProp(name: String): String? =
            System.getenv(name)?.takeIf { it.isNotBlank() }
                ?: (project.findProperty(name) as? String)?.takeIf { it.isNotBlank() }

        val ksPass = signingProp("MILO_KEYSTORE_PASSWORD")
        val ksPath = signingProp("MILO_KEYSTORE_PATH")
            ?: file("keystore/nexusai-release.p12").takeIf { it.isFile }?.absolutePath
        val kAlias = signingProp("MILO_KEY_ALIAS") ?: "nexusai"
        val kPass = signingProp("MILO_KEY_PASSWORD") ?: ksPass
        if (ksPath != null && ksPass != null && kAlias.isNotBlank() && kPass != null) {
            create("release") {
                storeFile = file(ksPath)
                storePassword = ksPass
                keyAlias = kAlias
                keyPassword = kPass
                storeType = "PKCS12"
            }
        }
    }

    buildTypes {
        release {
            signingConfigs.findByName("release")?.let { signingConfig = it }
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }

    lint {
        abortOnError = true
        warningsAsErrors = false
        checkReleaseBuilds = true
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("androidx.activity:activity:1.8.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("com.google.zxing:core:3.5.3")
    implementation("com.github.mwiede:jsch:0.2.21")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20240303")
}

val hostJniOutDir = layout.buildDirectory.dir("host-jni")

val buildHostUiPhysics by tasks.registering {
    val cppDir = file("src/main/cpp")
    inputs.files(
        file("src/main/cpp/ui_physics_engine.cpp"),
        file("src/main/cpp/milo_native_core.cpp"),
        file("src/main/cpp/milo_native.h"),
    )
    outputs.dir(hostJniOutDir)
    doLast {
        val outDir = hostJniOutDir.get().asFile
        outDir.mkdirs()
        val osName = System.getProperty("os.name").lowercase()
        val isMac = osName.contains("mac") || osName.contains("darwin")
        val isLinux = osName.contains("linux")
        if (!isMac && !isLinux) return@doLast

        val javaHome = File(System.getProperty("java.home"))
        val includeDir = listOf(File(javaHome, "include"), File(javaHome.parentFile ?: javaHome, "include"))
            .firstOrNull { File(it, "jni.h").isFile } ?: return@doLast
        val platformInclude = File(includeDir, if (isMac) "darwin" else "linux")
        val libFile = File(outDir, if (isMac) "libuiphysics.dylib" else "libuiphysics.so")
        val cmd = mutableListOf(
            "c++",
            "-std=c++20",
            "-O2",
            "-Wall",
            "-Wextra",
            if (isMac) "-dynamiclib" else "-shared",
            "-fPIC",
            "-I", includeDir.absolutePath,
            "-I", platformInclude.absolutePath,
            "-I", cppDir.absolutePath,
            File(cppDir, "ui_physics_engine.cpp").absolutePath,
            File(cppDir, "milo_native_core.cpp").absolutePath,
            "-o", libFile.absolutePath,
        )
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        val output = proc.inputStream.bufferedReader().readText()
        val code = proc.waitFor()
        if (code != 0) {
            throw GradleException("Failed to build host JNI libuiphysics (exit $code):\n$output")
        }
    }
}

tasks.withType<Test>().configureEach {
    dependsOn(buildHostUiPhysics)
    doFirst {
        val jniPath = hostJniOutDir.get().asFile.absolutePath
        val existing = System.getProperty("java.library.path").orEmpty()
        systemProperty(
            "java.library.path",
            if (existing.isBlank()) jniPath else "$jniPath${File.pathSeparator}$existing"
        )
    }
}
