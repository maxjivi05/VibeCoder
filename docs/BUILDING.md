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
