import org.gradle.api.tasks.Exec

/*
 * Native libass for the subtitle renderer (ass-kt / ass-media from libass-android load
 * `libass.so`). Built from source with libass-cmake (pinned submodule) instead of the prebuilt
 * `io.github.peerless2012:ass` package, for one reason: FriBidi (LGPL-2.1) must be linked
 * dynamically as its own `libfribidi.so`, so it can be replaced. Everything else (libass ISC,
 * FreeType FTL, HarfBuzz MIT, fontconfig, Expat MIT, libunibreak zlib) is linked into libass.so
 * like upstream does.
 */
plugins {
    alias(libs.plugins.android.library)
}

android {
    namespace = "dev.emil.hikari.libass"
    compileSdk = 37
    ndkVersion = "30.0.16248370"

    defaultConfig {
        minSdk = 26
        externalNativeBuild {
            cmake {
                arguments += listOf("-DANDROID_STL=c++_shared")
            }
        }
        ndk {
            // Pixel / current phones, older 32-bit phones and the emulator
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
    }

    buildTypes {
        // the native build is slow; both variants use the optimized build
        debug { externalNativeBuild { cmake { arguments += listOf("-DCMAKE_BUILD_TYPE=Release") } } }
        release { isMinifyEnabled = false }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
}

dependencies {
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.ui)
    implementation(libs.media3.effect)
    implementation("androidx.annotation:annotation:1.9.1")
    implementation("androidx.annotation:annotation-experimental:1.5.1")
}

/**
 * The sources come straight from git (no generated configure scripts); run the autogen steps
 * once, as libass-cmake's README describes. Needs autoconf, automake, libtool, gettext/autopoint,
 * perl, gperf, meson and ninja on the build machine.
 */
val prepareLibassSources by tasks.registering(Exec::class) {
    description = "Runs autogen.sh/buildconf.sh of the libass dependencies (once)."
    // plain File captured locally: the configuration cache can't serialize script references
    val cmakeSrc: File = layout.projectDirectory.dir("src/main/cpp/libass-cmake/src").asFile
    onlyIf {
        listOf("unibreak", "fribidi", "fontconfig", "ass").any { !File(cmakeSrc, "$it/configure").isFile } ||
            !File(cmakeSrc, "expat/expat/configure").isFile
    }
    workingDir = cmakeSrc
    commandLine(
        "sh", "-c",
        "set -e; " +
            "(cd expat/expat && [ -f configure ] || ./buildconf.sh); " +
            "for d in unibreak fribidi fontconfig ass; do (cd \$d && [ -f configure ] || NOCONFIGURE=1 ./autogen.sh); done",
    )
}
tasks.matching { it.name.startsWith("configureCMake") || it.name.startsWith("buildCMake") }.configureEach {
    dependsOn(prepareLibassSources)
}
