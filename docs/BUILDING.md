# Building and releasing

## Requirements

JDK 21, Android SDK 36, NDK `27.3.13750724` and CMake 3.22.1.

## Build

```bash
./gradlew :app:assembleDebug
```

```bash
./gradlew :app:testDebugUnitTest
```

Add `-DliveNet=true` to the test command to include the tests that query live web and model
services.

Every push is tested and built by the Build workflow. Its APK is attached to the run as `VibeCoder-apk`.

## Releases

In GitHub, open Actions > Release > Run workflow, type the version (such as `1.1.0`) and run it. The workflow tests the
code, builds and signs the APK, tags the commit `v1.1.0` and publishes the release with the APK and its checksum. The
version has to be higher than the last release. Other builds take the version of the newest `v*` tag; pass
`-PappVersion=1.1.0` to choose one.

Signing uses four repository secrets: `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS` and
`SIGNING_KEY_PASSWORD`. The Release workflow stops if they are missing or belong to another key, because Android only
installs an update signed with the same key. Without them, the Build workflow uses a temporary key.

## Target SDK

`targetSdk` is pinned to 28 deliberately: it places the app in the `untrusted_app_27` SELinux
domain, which is what allows binaries in app storage to `exec`. Raising it breaks the bundled shell
toolchain.

## Media engines

The two media libraries in `app/src/main/jniLibs/arm64-v8a/` are built from these sources, including their
submodules:

- https://github.com/happyyzy/stable-diffusion.cpp at `1204a2d4cdebe9aae012d1e06a61e5e0a978e1c1`
- https://github.com/0xShug0/audio.cpp at `488cdc6f4b2e16ce01f000c5d93e717e70c0ff76`

The Media engine workflow builds the picture library, because its NPU part needs Qualcomm's toolchain. It runs when `media-engine/`
changes, or from Actions > Media engine > Run workflow. From its `media-pictures` result, copy `libmedia_pictures.so` to the folder
above and pack the `libggml-htp-*.so` files:

```bash
zip -0 hexagon-pictures.zip libggml-htp-*.so && xz -9 hexagon-pictures.zip && mv hexagon-pictures.zip.xz app/src/main/assets/
```

The audio library builds on any computer with NDK 27.3.13750724:

```bash
cmake -G Ninja -S media-engine -B build-audio -DPART=audio -DSOURCE=PATH_TO_AUDIO -DCMAKE_TOOLCHAIN_FILE=$ANDROID_NDK_HOME/build/cmake/android.toolchain.cmake -DANDROID_ABI=arm64-v8a -DANDROID_PLATFORM=android-27 -DANDROID_STL=c++_static -DCMAKE_BUILD_TYPE=Release
ninja -C build-audio media_audio
```

Without the Android options the same folder builds `media_probe`, which creates files on a PC.
