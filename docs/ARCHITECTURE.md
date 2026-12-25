# How VibeCoder is built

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
- On the NPU, a model that would only just fit in free memory is loaded with less to spare instead of getting a short context.
  Everything together stays below half of the memory.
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

## Tasks

`agent/TaskMemory.kt` holds one ordered list: research, the model's own steps, tasks the user added, files to create, and the
quality check. The check is there by default from Medium effort up; removing it skips it, and adding it at Low turns it on. The
model can only change its own steps and tick off the user's. It is reminded of open user tasks before it may finish.

## Creating images, video and audio

- The model calls `create_media`, which only adds a task. When its other work is done, `agent/AgentLoop.kt` unloads the chat
  model, makes every waiting file, loads the chat model again and lets it check the project.
- `media/MediaCatalog.kt` lists the models with their files, licence and memory need. `media/MediaRanking.kt` sorts them by
  quality, waiting time and memory. Times measured on the phone replace the estimates.
- Each file is made in a separate process (`media/MediaService.kt`), so running out of memory does not close the app. It tries
  the NPU, then the graphics chip, then the processor, as far as the model supports them. A combination that failed is skipped
  until the app is updated or **Use the NPU** is turned on again. The Models screen shows why the NPU failed.
- FLUX.2 klein 4B and Z-Image Turbo run on the NPU, and make 1024 pixel pictures there on phones with 16 GB. The part that
  reads the prompt always runs on the processor, because the NPU was only proven for another format of that file. Video, the smaller
  picture models and audio do not use it.
- If no suitable model is downloaded, the chat offers the recommended one. Each file is created as soon as its model has
  arrived, and the chat model that was in use is loaded again.
- A request that is only for a file, such as "make an image of a fox", skips the agent. The chat model just describes what to
  create, after researching it if the effort asks for that, and the app does the rest.
- `agent/MediaIntent.kt` notices a request for a new file. If the chat model finishes without making one, it is reminded once.
- `libmedia_pictures.so` is stable-diffusion.cpp for Snapdragon, commit `1204a2d`, on the processor, Adreno OpenCL and Hexagon v73 to v81 (newer ones run the
  v81 code). Its NPU libraries are in `app/src/main/assets/hexagon-pictures.zip.xz`.
  `libmedia_audio.so` is audio.cpp `v0.9.9`, on the processor. Both are built from `media-engine/`; see
  [Building](BUILDING.md). A category is shown only when its library is in the APK and the processor supports it.
- `ui/components/ClipPlayer.kt` plays sounds and videos in the chat and the file viewer. Only one plays at a time.

## Logs

- A log or log zip arrives from the attach button or from another app's Share menu (`Shared.kt`). `logs/LogArchive.kt` unpacks
  zips, and `logs/LogReader.kt` scans every line.
- `skill-sets/droiddeck/logs.json` holds DroidDeck's known problems, start-up steps and harmless lines. The scan states a verdict and
  how the session ended, so the chat model does not have to judge that alone.
- Only the newest session of a zip is judged. Steam's own logs run over many days, so lines from before the session started are
  skipped, and so is noise after a clean exit. The review also lists each game start: how long it ran and whether its window was seen.
- A DroidDeck log always loads the DroidDeck skills. Other logs load the general log guide.
- `logs/LogResearch.kt` then looks for known fixes. `archive.json` next to it holds the app's public fixes, open reports, releases,
  real settings and developer notes, so this also works without internet. Online, GitHub is asked only for what is newer than the archive.
  If nothing matches clearly and there is internet, the normal web research runs too. Without a log, the answer asks for one.
  `logs/KnownReports.kt` ranks the reports, prefers fixes made soon after the version of the log, leaves out
  abandoned fixes, and works out which release first had each fix, so the answer can say which version to update to. Logs from
  other apps use the normal web research.
- Update the archive: `python3 tools/skills/droiddeck_archive.py <DroidDeck source> skill-sets/droiddeck/archive.json` (needs `gh`).

## Skill sets

Skills that only some people need are not in the APK. Each folder in `skill-sets/` holds `set.json` (id, name, when to use it), `skills/*.md`
and optionally `logs.json` with its `archive.json`. After a merge to `main`, the Skill sets workflow builds the changed sets with
`tools/skills/build_sets.py` and uploads them with the list `skill-sets.json` to the `skill-sets` release. That release stays a pre-release, so the
app remains the latest release. A set's version rises by itself when its files change.

`skills/SkillSets.kt` reads the list, saves it for offline use, and offers a set when the request names it, a shared log belongs to it, or
the model picks it for the task. The task waits for the answer. A download is checked against its SHA-256 and replaces the old set only
when it is complete. Scheduled tasks never ask.
- After a shared log, `StepLimit` allows a few more file reads and then asks for the answer, unless a repository is open.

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

## Voice and media

`voice/MediaReader.kt` decodes the sound of audio and video files with Android's own decoders and turns it into 16 kHz mono. It also
takes up to eight evenly spread frames from a video; how many are sent depends on the context size. `voice/Transcriber.kt` cuts long
recordings at quiet moments into parts of up to two minutes, skips silence and runs whisper.cpp on the rest.

## Code layout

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
| `java/.../media/` | Creating images, video and audio: models, ranking, the separate process, file writers |
| `java/.../connectors/` | MCP client, sign-in and connector presets |
| `java/.../voice/` | Recording, reading sound and pictures out of media files, transcribing |
| `java/.../schedule/` | Scheduled tasks |
| `java/.../skills/` | Skill storage and downloadable sets; the included skills are in `assets/skills/`, the sets in `skill-sets/` |
| `java/.../downloader/` | Model catalog, scan, ranking, published scores, speed, downloads |
| `java/.../workspace/` | Projects, indexing, git |
| `java/.../ui/` | Compose screens and components |
