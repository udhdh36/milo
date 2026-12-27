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
        versionCode = 93
        versionName = "2.35.22"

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

    sourceSets {
        getByName("main") {
            jniLibs.srcDir(layout.buildDirectory.dir("generated/tsnet-jniLibs"))
        }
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
val tsnetJniOutDir = layout.buildDirectory.dir("generated/tsnet-jniLibs")
val tsnetOmitTags = "milotsnet_jni,ts_omit_aws,ts_omit_bird,ts_omit_completion,ts_omit_dbus,ts_omit_drive,ts_omit_kube,ts_omit_logtail,ts_omit_ssh,ts_omit_synology,ts_omit_systray,ts_omit_taildrop,ts_omit_tpm,ts_omit_wakeonlan,ts_omit_webclient"

fun findGoBinary(): String {
    val envGo = System.getenv("GO_BIN")?.takeIf { it.isNotBlank() && File(it).canExecute() }
    if (envGo != null) return envGo
    val pathDirs = System.getenv("PATH").orEmpty().split(File.pathSeparator)
    for (dir in pathDirs + listOf("/opt/homebrew/bin", "/usr/local/go/bin", "/usr/local/bin")) {
        if (dir.isBlank()) continue
        val cand = File(dir, "go")
        if (cand.isFile && cand.canExecute()) return cand.absolutePath
    }
    throw GradleException("Go toolchain not found for building embedded Tailscale (libmilotsnet)")
}

val buildAndroidTsnetJni by tasks.registering {
    val daemonDir = rootProject.file("daemon")
    inputs.files(
        File(daemonDir, "go.mod"),
        File(daemonDir, "go.sum"),
        fileTree(File(daemonDir, "internal/tsnetembed")),
        fileTree(File(daemonDir, "cmd/milotsnet")),
    )
    outputs.dir(tsnetJniOutDir)
    doLast {
        val goBin = findGoBinary()
        val ndkRoot = android.ndkDirectory
        val prebuiltRoot = File(ndkRoot, "toolchains/llvm/prebuilt")
            .listFiles()
            ?.firstOrNull { File(it, "bin").isDirectory }
            ?: throw GradleException("Android NDK LLVM toolchain not found under $ndkRoot")
        val binDir = File(prebuiltRoot, "bin")
        val outBase = tsnetJniOutDir.get().asFile

        val targets = listOf(
            Triple("arm64-v8a", "arm64", File(binDir, "aarch64-linux-android26-clang")),
            Triple("x86_64", "amd64", File(binDir, "x86_64-linux-android26-clang")),
        )
        for ((abi, goArch, clangBin) in targets) {
            if (!clangBin.canExecute()) {
                throw GradleException("Missing NDK clang compiler for $abi: ${clangBin.absolutePath}")
            }
            val abiDir = File(outBase, abi).apply { mkdirs() }
            val outSo = File(abiDir, "libmilotsnet.so")
            val pb = ProcessBuilder(
                goBin,
                "build",
                "-tags", tsnetOmitTags,
                "-buildmode=c-shared",
                "-trimpath",
                "-ldflags=-s -w",
                "-o", outSo.absolutePath,
                "./cmd/milotsnet",
            ).directory(daemonDir).redirectErrorStream(true)
            pb.environment()["CGO_ENABLED"] = "1"
            pb.environment()["GOOS"] = "android"
            pb.environment()["GOARCH"] = goArch
            pb.environment()["CC"] = clangBin.absolutePath
            pb.environment()["CGO_LDFLAGS"] = "-Wl,-z,max-page-size=16384"
            val proc = pb.start()
            val log = proc.inputStream.bufferedReader().readText()
            val exitCode = proc.waitFor()
            File(abiDir, "libmilotsnet.h").delete()
            if (exitCode != 0) {
                throw GradleException("Failed to build libmilotsnet.so for $abi (exit $exitCode):\n$log")
            }
        }
    }
}

tasks.matching {
    (it.name.startsWith("merge") && it.name.endsWith("JniLibFolders")) ||
        (it.name.startsWith("merge") && it.name.endsWith("NativeLibs"))
}.configureEach {
    dependsOn(buildAndroidTsnetJni)
}

val buildHostUiPhysics by tasks.registering {
    val cppDir = file("src/main/cpp")
    val daemonDir = rootProject.file("daemon")
    inputs.files(
        file("src/main/cpp/ui_physics_engine.cpp"),
        file("src/main/cpp/milo_native_core.cpp"),
        file("src/main/cpp/milo_native.h"),
        File(daemonDir, "go.mod"),
        File(daemonDir, "go.sum"),
        fileTree(File(daemonDir, "internal/tsnetembed")),
        fileTree(File(daemonDir, "cmd/milotsnet")),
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

        val goBin = runCatching { findGoBinary() }.getOrNull()
        if (goBin != null) {
            val tsLibFile = File(outDir, if (isMac) "libmilotsnet.dylib" else "libmilotsnet.so")
            val tsPb = ProcessBuilder(
                goBin,
                "build",
                "-tags", tsnetOmitTags,
                "-buildmode=c-shared",
                "-trimpath",
                "-ldflags=-s -w",
                "-o", tsLibFile.absolutePath,
                "./cmd/milotsnet",
            ).directory(daemonDir).redirectErrorStream(true)
            tsPb.environment()["CGO_ENABLED"] = "1"
            tsPb.environment()["CGO_CFLAGS"] = "-I${includeDir.absolutePath} -I${platformInclude.absolutePath}"
            val tsProc = tsPb.start()
            val tsOut = tsProc.inputStream.bufferedReader().readText()
            val tsCode = tsProc.waitFor()
            File(outDir, "libmilotsnet.h").delete()
            if (tsCode != 0) {
                throw GradleException("Failed to build host JNI libmilotsnet (exit $tsCode):\n$tsOut")
            }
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
