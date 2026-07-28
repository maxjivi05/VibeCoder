# VibeCoder

An on-device AI coding assistant for Android. Runs a local GGUF model through llama.cpp on
the Snapdragon Hexagon NPU (falling back to CPU), and gives it real tools: a shell with a
bundled Termux userland, file read/write/edit, git, and web research.

## Requirements

- Android device, `arm64-v8a` only
- Android NDK `27.3.13750724`, CMake 3.22.1
- ~6 GB RAM for the default model (Gemma 4 E4B q4_0); the context window is sized from
  device RAM at startup

## Build

```bash
./gradlew :app:assembleDebug
```

```bash
./gradlew :app:testDebugUnitTest
```

The prebuilt llama.cpp / Hexagon shared libraries are committed under
`app/src/main/jniLibs/arm64-v8a/` and `app/src/main/assets/hexagon/`; `native/llama-hexagon/`
holds the staging copies. See `BAZEL_BUILD.md` for the NPU bridge build notes.

## Layout

| Path | What lives there |
| --- | --- |
| `app/src/main/cpp/llama_jni.cpp` | JNI bridge: tokenize → decode → sample, prefix caching, mtmd |
| `app/src/main/java/.../ai/` | Engine, session/prompt construction, streaming |
| `app/src/main/java/.../agent/` | Agent loop, tool-call parsing, tool registry, context compression |
| `app/src/main/java/.../workspace/` | Project indexing, git integration |
| `app/src/test/` | JVM unit tests for prompt building, parsing and compression |

## Notes

`targetSdk` is pinned to 28 deliberately: it places the app in the `untrusted_app_27`
SELinux domain, which is what allows binaries in app storage to `exec`. Raising it breaks
the bundled shell toolchain.
