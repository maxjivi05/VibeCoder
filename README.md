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

Every push is tested and built by the Build workflow. Its APK is attached to the run as `VibeCoder-apk`.

## Releases

In GitHub, open Actions > Release > Run workflow, type the version (such as `1.1.0`) and run it. The workflow tests the
code, builds and signs the APK, tags the commit `v1.1.0` and publishes the release with the APK and its checksum. The
version has to be higher than the last release. Other builds take the version of the newest `v*` tag; pass
`-PappVersion=1.1.0` to choose one.

Signing uses four repository secrets: `SIGNING_KEYSTORE_BASE64`, `SIGNING_STORE_PASSWORD`, `SIGNING_KEY_ALIAS` and
`SIGNING_KEY_PASSWORD`. The Release workflow stops if they are missing or belong to another key, because Android only
installs an update signed with the same key. Without them, the Build workflow uses a temporary key.

## Engine and tools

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
| `cpp/speech_jni.cpp` | Speech recognition with whisper.cpp, built against the same ggml libraries |
| `cpp/memory_speed.cpp` | Times memory reads to estimate model speed |
| `cpp/idle_memory.cpp` | Pages idle model memory out to zRAM |
| `java/.../ai/` | Engine, memory planner, prompt building, output parsing |
| `java/.../agent/` | Agent loop, task memory, compression, checkpoints, approvals |
| `java/.../agent/tools/` | The tools the model can call |
| `java/.../connectors/` | MCP client, sign-in and connector presets |
| `java/.../voice/` | Recording, reading sound and pictures out of media files, transcribing |
| `java/.../schedule/` | Scheduled tasks |
| `java/.../skills/` | Skill storage; the included skills are in `assets/skills/` |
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
- Compression starts when the next step would probably not fit, judged by how much recent steps added, or a little earlier
  when a plan step was just finished. How much is kept word for word depends on the context size and on how fast the device reads
  a prompt. A nearly full chat is also tidied 20 seconds after a reply, unless the device is hot, saving power or low on battery.
- Outdated copies of files are dropped first. If that is not enough, the model writes down its findings, what is done and what is left, and those notes replace the older
  steps. Findings are then kept word for word through later rounds. The visible chat stays complete.
- A task stops after 40 steps without progress and after 120 at most. An answer that leaves its own plan unfinished, or
  that was cut off by the length limit, is sent back to be completed. A file that is longer than one reply is saved as far as it
  got and continued from there.

## Effort

Chosen in the chat or on the Models screen. Web research runs before the work, is shortened to short notes with links, and is
stored for that chat until the task is done.

| Effort | Research | Review |
| --- | --- | --- |
| Low | One search | None |
| Medium | One search | Once at the end |
| High | Two searches, one more when stuck | Twice at the end |
| Very high | Three searches, up to three more when stuck | During the work and three times at the end |

## Skills

Short instructions for a kind of work, such as web design, debugging or study guides. Before a task the model is asked which of
them fit, and it can load others while it works. The Skills tab turns them on and off, edits them, and adds new ones from text, a
file or a link to a `SKILL.md`.

## Schedule

Tasks run once, daily, weekly or monthly, also while the app is closed, each in its own chat, and end with a notification.
Anything that needs approval waits 15 minutes for an answer and is then declined.

## Connectors

MCP servers over HTTP, with sign-in (OAuth) or an access token. Tools, resources and prompts are supported. Gmail, Calendar,
Drive, Docs, Sheets and Tasks use Google's own servers and need a free client ID of your own, once: the app opens Google's setup
page and asks for the ID and secret.

## Safety

Risky shell commands, root, pushes, GitHub writes, connector writes and edits outside the project
always ask first. Edits inside the project can ask too, and shell commands
that write outside it count as edits outside the project. After private data was read through a connector, web lookups and shell
commands that go online ask first, and automatic research stops for that chat. File edits of a turn can be viewed and undone, including
plain shell writes such as `>`, `sed -i`, `cp` and `mv`; files that a program or script changes by itself cannot. Tokens are stored
encrypted and removed from shell output.

## Notes

`targetSdk` is pinned to 28 deliberately: it places the app in the `untrusted_app_27` SELinux
domain, which is what allows binaries in app storage to `exec`. Raising it breaks the bundled shell
toolchain.

## Support

If VibeCoder saves you some time, you can [buy me a coffee through PayPal](https://paypal.me/MaxJividen).

## Credits and licence

- [llama.cpp](https://github.com/ggml-org/llama.cpp), ggml, mtmd and its chat template code in `app/src/main/cpp/common` (MIT)
- [whisper.cpp](https://github.com/ggml-org/whisper.cpp) 1.9.6 (MIT) and OpenAI's [Whisper](https://github.com/openai/whisper) models (MIT) for speech recognition
- [JSON for Modern C++](https://github.com/nlohmann/json) (MIT)
- [DroidDeck](https://github.com/Droid-Deck/DroidDeck) for the idle memory page-out approach and the visual style the interface follows
- [Superpowers](https://github.com/obra/superpowers) (MIT, Jesse Vincent) for ideas in the debugging, testing and planning skills
- [Agent Skills](https://github.com/anthropics/skills) (Apache-2.0) for the `SKILL.md` format and ideas in the web design skill
- [Termux](https://github.com/termux/termux-packages) packages for the shell userland
- [JGit](https://www.eclipse.org/jgit/), [jsoup](https://jsoup.org), [OkHttp](https://square.github.io/okhttp/),
  [Shizuku](https://github.com/RikkaApps/Shizuku), [XZ for Java](https://tukaani.org/xz/java.html)
