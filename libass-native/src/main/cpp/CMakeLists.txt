cmake_minimum_required(VERSION 3.22.1)

# Cross-compiling must never pick up libraries of the build machine through pkg-config (e.g. a
# host json-c makes fontconfig link a test program against it). Every autotools project here
# uses --prefix=${CMAKE_BINARY_DIR}, and autoconf sources <prefix>/share/config.site on its own:
# restrict pkg-config to what this build installed.
file(WRITE ${CMAKE_BINARY_DIR}/share/config.site
        "PKG_CONFIG_LIBDIR=${CMAKE_BINARY_DIR}/lib/pkgconfig:${CMAKE_BINARY_DIR}/share/pkgconfig\nexport PKG_CONFIG_LIBDIR\n")

# zlib comes with the NDK (libz.so in the sysroot) but has no .pc file; FreeType's
# Requires.private needs one.
file(WRITE ${CMAKE_BINARY_DIR}/lib/pkgconfig/zlib.pc
        "Name: zlib\nDescription: zlib from the Android NDK sysroot\nVersion: 1.3\nLibs: -lz\nCflags:\n")

# libass and its dependencies, built from source (pinned submodule, see libass-cmake/README.md).
add_subdirectory(libass-cmake)

project("hikari_libass" C)

include_directories(${CMAKE_BINARY_DIR}/include)
link_directories(${CMAKE_BINARY_DIR}/lib)

# --- FriBidi (LGPL-2.1) as its own shared library -------------------------------------------
# libass-cmake builds libfribidi.a; it is turned (linker flags, not file paths: the archives
# only exist after the ExternalProject builds ran) into libfribidi.so here (same objects, -fPIC),
# with an unversioned SONAME so Android can load it from the APK. Replacing libfribidi.so with
# another build of the public FriBidi API works without touching libass.so.
add_library(fribidi SHARED empty.c)
add_dependencies(fribidi ep_fribidi)
target_link_libraries(fribidi PRIVATE
        "-Wl,--whole-archive" "-l:libfribidi.a" "-Wl,--no-whole-archive")
set_target_properties(fribidi PROPERTIES OUTPUT_NAME "fribidi")

# --- libass.so (the name libasskt.so from ass-kt links against) -----------------------------
add_library(ass SHARED empty.c)
add_dependencies(ass ep_ass)
# PRIVATE: the static archives belong into libass.so only, not into everything linking it
target_link_libraries(ass PRIVATE
        "-Wl,--whole-archive" expat fontconfig "-l:libass.a" freetype harfbuzz unibreak "-Wl,--no-whole-archive"
        fribidi
        z)

# --- libasskt.so: JNI bridge of ass-kt (libass-android, MIT), built against our libass.so -----
add_library(asskt SHARED AssKt.c)
add_dependencies(asskt ep_ass ep_fontconfig)
target_link_libraries(asskt PRIVATE ass android jnigraphics GLESv2 z log)
