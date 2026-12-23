# VibeCoder

An on-device coding agent for Android. It runs a local GGUF model through llama.cpp, on the
Snapdragon Hexagon NPU where possible and on the CPU otherwise, and gives it real tools: files,
a shell with a Termux userland, git, GitHub, web research and MCP connectors.

## Requirements

- Android 8.1 or newer, `arm64-v8a` only
- 4 GB of memory or more; the app picks a model and context size that fit the device
- To build: JDK 21, Android SDK 36, NDK `27.3.13750724`, CMake 3.22.1

## Build

```bash
./gradlew :app:assembleDebug
```

```bash
./gradlew :app:testDebugUnitTest
```

Add `-DliveNet=true` to the test command to include the tests that query live web and model
services.

Tools are offered in each model's own format. `chat_format.cpp` reads the chat template inside the GGUF
with llama.cpp's `common` code (from the same tag), limits tool calls to valid ones while the model writes,
and reads the reply back. Models whose template has no tool support get the tools as text instead.

The prebuilt engine is llama.cpp `b13623`. `libllama`, `libggml`, `libggml-base` and `libggml-cpu` in
`app/src/main/jniLibs/arm64-v8a/` are built from that tag with `GGML_HEXAGON=ON`, `GGML_HEXAGON_STUB=ON`
and `GGML_OPENCL=OFF`. `libggml-hexagon` is built from the
same tag with `app/src/main/cpp/patches/ggml-hexagon-recover.patch`, which reports NPU failures to the
caller instead of aborting the app and falls back to the 32-bit window when an extended mapping is refused. It also adds `ggml_backend_hexagon_release_sessions`, which powers the NPU down when a model is unloaded. The NPU libraries in `app/src/main/assets/hexagon.zip.xz` come from the official `llama-b13623-bin-android-arm64-snapdragon.tar.gz` release
(SHA-256 `ed99d57adc291173a8285c40d44a2d2b56a1562191f17470df8ebd4639cdfaa2`). Update all of them, the
headers and `cpp/mtmd` together.

Models are listed three ways: Best (strong and quick, about 20 tokens/s or more), Fastest, and Most capable (the strongest
one that stays usable). All three use size, age, published benchmark results, measured or estimated speed on the chip, and
whether the model fits in memory for the NPU.

Exit (Back on the chat, or the chat menu) and swiping the app away stop tasks, downloads and shell processes, unload the
model and end the app. Home keeps work running; a model left idle on the NPU for ten minutes in the background is unloaded.

NPU generations covered: Hexagon v73, v75, v79, v81 and v85. v81 and newer run the whole model in one NPU session; older
ones split large models across several.

## Layout

Paths are relative to `app/src/main/`.

| Path | What lives there |
| --- | --- |
| `cpp/llama_jni.cpp` | JNI bridge: tokenize, decode, sample, prefix cache, images and audio |
| `cpp/memory_speed.cpp` | Times memory reads to estimate model speed |
| `cpp/idle_memory.cpp` | Pages idle model memory out to zRAM |
| `java/.../ai/` | Engine, memory planner, prompt building, output parsing |
| `java/.../agent/` | Agent loop, task memory, compression, checkpoints, approvals |
| `java/.../agent/tools/` | The tools the model can call |
| `java/.../connectors/` | MCP client and connector presets |
| `java/.../downloader/` | Model catalog, scan, ranking, published scores, speed, downloads |
| `java/.../workspace/` | Projects, indexing, git |
| `java/.../ui/` | Compose screens and components |

## Models

A small built-in list works offline. Twice a day, and when you tap refresh on the Models screen,
the app asks Hugging Face for new GGUF models from Google, Qwen, ggml-org, unsloth and bartowski.
It keeps those that support tool calls, that the bundled llama.cpp can load (it reads the
architecture names out of `libllama.so`) and that fit in memory. "Best for this device" weighs
size, speed, release date, adoption and coding focus; models larger than half the device's memory
rank lower. Models that need a newer runtime are counted but not offered.

## Memory and context

- The context window is sized from free memory and the model's own dimensions. Settings can cap it, or raise it to 64K where
  the model and the free memory allow.
- A model that does not fit comfortably is read from storage on demand and runs on the CPU, slower.
- An app cannot create a zRAM device. While idle, the engine hands its cold memory to the one Android
  already has with `MADV_PAGEOUT`.
- The goal, plan, notes and changed files are stored apart from the chat and sent with every request,
  so they survive compression and restarts.
- When the context fills up, also in the middle of a task, outdated copies of files are dropped first. If that is
  not enough, the model writes down its findings, what is done and what is left, and those notes replace the older
  steps. Findings are then kept word for word through later rounds. The visible chat stays complete.
- A task stops after 40 steps without progress and after 120 at most. An answer that leaves its own plan unfinished, or
  that was cut off by the length limit, is sent back to be completed.

## Safety

Risky shell commands, root, pushes, GitHub writes, connector writes and edits outside the project
always ask first. Edits inside the project can ask too, and shell commands
that write outside it count as edits outside the project. File edits of a turn can be viewed and undone, including
plain shell writes such as `>`, `sed -i`, `cp` and `mv`; files that a program or script changes by itself cannot. Tokens are stored
encrypted and removed from shell output.

## Notes

`targetSdk` is pinned to 28 deliberately: it places the app in the `untrusted_app_27` SELinux
domain, which is what allows binaries in app storage to `exec`. Raising it breaks the bundled shell
toolchain.

## Credits and licence

- [llama.cpp](https://github.com/ggml-org/llama.cpp), ggml, mtmd and its chat template code in `app/src/main/cpp/common` (MIT)
- [JSON for Modern C++](https://github.com/nlohmann/json) (MIT)
- [DroidDeck](https://github.com/Droid-Deck/DroidDeck) for the idle memory page-out approach and the visual style the interface follows
- [Termux](https://github.com/termux/termux-packages) packages for the shell userland
- [JGit](https://www.eclipse.org/jgit/), [jsoup](https://jsoup.org), [OkHttp](https://square.github.io/okhttp/),
  [Shizuku](https://github.com/RikkaApps/Shizuku), [XZ for Java](https://tukaani.org/xz/java.html)
