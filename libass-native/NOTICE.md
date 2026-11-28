# libass-native

Native subtitle rendering for Hikari.

| Part | Origin | License |
|---|---|---|
| `src/main/java/io/github/peerless2012/**`, `src/main/cpp/AssKt.c` | [libass-android](https://github.com/peerless2012/libass-android) v0.5.1 (commit 504f64a), modules `lib_ass_kt` and `lib_ass_media`; only change: `AssHandler.kt` no longer logs media items, tracks or formats | MIT, see `LICENSE-libass-android` |
| `src/main/cpp/libass-cmake` (git submodule, commit d3f00a4) | [libass-cmake](https://github.com/peerless2012/libass-cmake) with libass 0.17.4, FreeType 2.13.3, HarfBuzz 11.x, FriBidi 1.0.16, fontconfig, Expat 2.7.1, libunibreak 6.1 | each project's own license (ISC, FTL, MIT, LGPL-2.1, MIT-style, MIT, zlib) |
| `src/main/cpp/CMakeLists.txt`, `build.gradle.kts` | Hikari | – |

Built from source (instead of the prebuilt `io.github.peerless2012:*` packages) so that
FriBidi (LGPL-2.1) is a separate, replaceable `libfribidi.so`, and the Kotlin part compiles
against Hikari's Media3 version.
