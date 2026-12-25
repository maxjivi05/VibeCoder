<p align="center">
  <img src="docs/media/banner.png" alt="VibeCoder" width="880">
</p>

<p align="center">
  <b>Describe what you want. Your phone builds it.</b><br>
  VibeCoder runs an open AI model on your Android device and gives it real tools: files, a shell, git, the web and your apps.
</p>

<p align="center">
  <a href="../../releases/latest"><img alt="Download the APK" src="https://img.shields.io/badge/Download-APK-1a9fff?style=for-the-badge&logo=android&logoColor=white"></a>
  <img alt="Android 8.1 or newer" src="https://img.shields.io/badge/Android-8.1%2B-3ddc84?style=for-the-badge&logo=android&logoColor=white">
  <img alt="Runs on NPU and CPU" src="https://img.shields.io/badge/Runs%20on-NPU%20%C2%B7%20CPU-22d3ee?style=for-the-badge">
  <a href="LICENSE"><img alt="Licence GPL-3.0" src="https://img.shields.io/badge/Licence-GPL--3.0-8a5cf6?style=for-the-badge"></a>
</p>

<p align="center">
  <a href="#-features">Features</a> ·
  <a href="#-get-started">Get started</a> ·
  <a href="#%EF%B8%8F-how-it-works">How it works</a> ·
  <a href="#-privacy-and-safety">Privacy and safety</a> ·
  <a href="#-documentation">Documentation</a> ·
  <a href="#-credits">Credits</a>
</p>

<p align="center">
  <img src="docs/media/showcase.png" alt="The chat, model list, skills and connectors in VibeCoder" width="880">
</p>

---

## ✨ Features

### Build

- 💬 **Coding agent**: ask for a feature, a fix or a whole page. It plans, edits files, runs commands and checks the result.
- 📁 **Projects**: open a folder, start fresh or clone a repository. View every change and undo a whole turn.
- 🖥️ **Shell and packages**: a real Linux shell that installs tools such as Python and Node.js when a task needs them.
- 🌿 **Git and GitHub**: commit, branch, push, and work with issues and pull requests.

### Understand

- 🎙️ **Voice input**: speak instead of typing. Speech becomes text on the device.
- 🎬 **Video, audio and images**: attach them to a message. Sound is transcribed, and models that see images also get
  pictures from the video.
- 🔎 **Web research**: searches, reads pages and keeps short notes with links while it works.
- 🎚️ **Effort**: Low answers quickly. Very high researches first, and reviews and tests its own work.

### Create

- 🎨 **Images, video, speech, music and sounds**: ask for a file and the app makes it on the device. It finishes the code first,
  switches to the right model, creates the files and switches back.
- 📥 **Models that fit**: Best, Fastest and Most capable for each kind. If one is missing, the chat offers it and finishes after the download.

### Automate

- ✅ **Tasks**: see what is planned, add your own tasks, and keep or remove the quality check.

- 🩺 **Log help**: share a log or log zip from an app to VibeCoder. It scans every line and explains the cause and the fix. DroidDeck
  logs are recognised, compared with its known problems and matched to fixes on its GitHub.
- 🧠 **Skills**: 19 included guides, from web design and debugging to study guides. Add your own.
- ⏰ **Schedule**: run tasks once, daily, weekly or monthly, also while the app is closed.
- 🔌 **Connectors**: Gmail, Calendar, Drive, Notion and more, or any MCP server.

---

## 🚀 Get started

**You need** a 64-bit ARM device with Android 8.1 or newer and at least 4 GB of memory. More memory runs better models. No root.

1. Download the APK from the [releases page](../../releases/latest) and install it. Allow installs from your browser if Android asks.
2. Open **Settings > Browse models**, download the one marked **Best for this device** and load it.
3. Open or create a project in **Workspace**.
4. Go to **Chat** and say what to build.

> [!TIP]
> Models on a phone are much smaller than the ones in the cloud. Clear, small steps work best, and important code deserves
> your own review.

<details>
<summary><b>🎙️ Turn on voice input and transcripts</b></summary>

<br>

Tap the microphone in the chat. The first time, VibeCoder asks to download speech recognition: **Fast** (82 MB) or
**Accurate** (264 MB), chosen in **Settings > Speech recognition**.

</details>

<details>
<summary><b>📧 Connect Gmail, Calendar and Drive</b></summary>

<br>

1. Open **Settings > Connectors** and turn on **Gmail**.
2. Pick your Google account and allow access.

To use a Google client ID of your own, tap the key icon. A build that is not [registered with Google](docs/GOOGLE.md) opens it by itself.

</details>

<details>
<summary><b>🐙 Connect GitHub</b></summary>

<br>

Add a GitHub token under **Settings > GitHub token** to clone private repositories, push, and work with issues and pull
requests.

</details>

---

## ⚙️ How it works

```mermaid
flowchart LR
    A[Your request<br>text, voice, media] --> B[Skills and<br>research]
    B --> C[Plan]
    C --> D[Model on<br>your device]
    D --> E[Tools<br>files, shell, git, web]
    E --> D
    D --> F[Review]
    F --> G[Result you can<br>view or undo]
```

<details>
<summary><b>🤖 Models</b></summary>

<br>

VibeCoder looks for new open models on Hugging Face twice a day and lists only those that work in the app and fit your device.

| List | Shows first |
| --- | --- |
| **Best** | Strong and quick, the balanced choice |
| **Fastest** | The highest speed on your chip |
| **Most capable** | The strongest model that stays usable |

You can also import a GGUF file of your own.

</details>

<details>
<summary><b>⚡ Speed: NPU and CPU</b></summary>

<br>

On supported Snapdragon chips, models that fit run on the NPU (Hexagon v73, v75, v79, v81 and v85). Everything else runs on the
CPU, and the app switches to the CPU by itself if the NPU fails. FLUX.2 klein 4B and Z-Image Turbo also create pictures on the NPU. An idle model is unloaded from the NPU after ten minutes in
the background.

</details>

<details>
<summary><b>🎚️ Effort</b></summary>

<br>

| Effort | Research | Review |
| --- | --- | --- |
| **Low** | One search | None |
| **Medium** | One search | Once at the end |
| **High** | Two searches, one more when stuck | Twice at the end |
| **Very high** | Three searches, up to three more when stuck | During the work and three times at the end |

</details>

<details>
<summary><b>🧵 Long tasks</b></summary>

<br>

The goal, plan, notes and changed files are stored apart from the chat, so the model keeps them when the chat gets long. Older
steps are shortened to notes just before the next step would no longer fit. The chat you see stays complete.

</details>

<details>
<summary><b>🎬 Video and audio</b></summary>

<br>

| Your model | Gets from a video | Gets from audio |
| --- | --- | --- |
| **Text only** | A transcript with times | A transcript with times |
| **Sees images** | The transcript and up to eight frames | A transcript with times |
| **Also hears audio** | The transcript and up to eight frames | The sound itself up to 30 seconds, otherwise a transcript |

Transcripts are saved in the project's `imports` folder.

</details>

<details>
<summary><b>🔌 Connectors</b></summary>

<br>

| For | Ready to connect |
| --- | --- |
| **Google** | Gmail, Calendar, Drive, Docs, Sheets, Tasks |
| **Work** | Notion, Todoist, Atlassian, Linear, Zapier |
| **Code and data** | GitHub, Supabase, Neon, Hugging Face |
| **Documentation** | Context7, DeepWiki, Grep, Microsoft Learn, Cloudflare Docs, AWS Knowledge |
| **Search** | Exa, Tavily |

Any other MCP server over HTTP can be added by its address, with sign-in or an access token.

</details>

---

## 🔒 Privacy and safety

- **On your device**: the model, speech recognition, your chats and your files.
- **Online only when used**: model downloads and the model list, web research, GitHub and the connectors you turn on.
- **Asks first**: risky commands, root, pushes, changes through GitHub or a connector, and edits outside the project.
- **Careful with private data**: once a connector's private data was read in a chat, web searches, online commands and public connectors need your approval.
- **Undo**: every file edit of a turn can be viewed and taken back. Files changed by a program it ran cannot.
- **Policy**: read the full [privacy policy](site/privacy.html).
- **Tokens** are stored encrypted, removed from tool output, and the GitHub token is only given to git commands and sent to GitHub.

---

## 📚 Documentation

- [How it is built](docs/ARCHITECTURE.md): engine, memory, compression, model ranking and code layout
- [Building and releasing](docs/BUILDING.md): build from source, tests, signing and releases
- [Google sign-in](docs/GOOGLE.md): registering the app and getting it verified

---

## 🙏 Credits

VibeCoder stands on open-source work. Thank you to everyone behind these projects.

<details>
<summary><b>🧠 AI engine</b></summary>

<br>

| Project | Used for | Licence |
| --- | --- | --- |
| [llama.cpp and ggml](https://github.com/ggml-org/llama.cpp) | Running models on the CPU and NPU, images and audio, chat formats | [MIT](https://github.com/ggml-org/llama.cpp/blob/master/LICENSE) |
| [whisper.cpp](https://github.com/ggml-org/whisper.cpp) | Speech recognition | [MIT](app/src/main/cpp/whisper/LICENSE) |
| [stable-diffusion.cpp](https://github.com/leejet/stable-diffusion.cpp) by leejet | Creating images and video | [MIT](https://github.com/leejet/stable-diffusion.cpp/blob/master/LICENSE) |
| [stable-diffusion.cpp for Snapdragon](https://github.com/happyyzy/stable-diffusion.cpp) by happyyzy | The version used here, with its Snapdragon changes | [MIT](https://github.com/happyyzy/stable-diffusion.cpp/blob/master/LICENSE) |
| [audio.cpp](https://github.com/0xShug0/audio.cpp) | Creating speech, music and sound effects | Apache-2.0 |
| [Whisper](https://github.com/openai/whisper) by OpenAI | Speech models, downloaded on request | [MIT](https://github.com/openai/whisper/blob/main/LICENSE) |

Language models are downloaded from [Hugging Face](https://huggingface.co) and keep their own licences, shown in the model list.

</details>

<details>
<summary><b>🧩 Native libraries</b></summary>

<br>

| Project | Used for | Licence |
| --- | --- | --- |
| [JSON for Modern C++](https://github.com/nlohmann/json) | Reading and writing JSON | [MIT](https://github.com/nlohmann/json/blob/develop/LICENSE.MIT) |
| [miniaudio](https://github.com/mackron/miniaudio) | Decoding audio | [Public domain or MIT-0](https://github.com/mackron/miniaudio/blob/master/LICENSE) |
| [Wuffs](https://github.com/google/wuffs) | Decoding images | [Apache-2.0 or MIT](app/src/main/cpp/vendor/wuffs/LICENSE) |
| [xxHash](https://github.com/Cyan4973/xxHash) | Hashing | [BSD-2-Clause](app/src/main/cpp/vendor/hash/xxhash/LICENSE) |
| [subprocess.h](https://github.com/sheredom/subprocess.h) | Part of the llama.cpp sources | [Unlicense](https://github.com/sheredom/subprocess.h/blob/master/LICENSE) |
| SHA-1, SHA-256 by Igor Pavlov, and rotate-bits by William Casarin | Hashing | Public domain and [MIT](app/src/main/cpp/vendor/hash/rotate-bits/LICENSE.md) |

</details>

<details>
<summary><b>📱 App libraries</b></summary>

<br>

| Project | Used for | Licence |
| --- | --- | --- |
| [Jetpack Compose and AndroidX](https://developer.android.com/jetpack/androidx) | Interface, storage and encryption | [Apache-2.0](https://www.apache.org/licenses/LICENSE-2.0) |
| [Kotlin, coroutines and serialization](https://github.com/JetBrains/kotlin) | Language and libraries | [Apache-2.0](https://github.com/JetBrains/kotlin/blob/master/license/LICENSE.txt) |
| [OkHttp](https://github.com/square/okhttp) | Network requests | [Apache-2.0](https://github.com/square/okhttp/blob/master/LICENSE.txt) |
| [jsoup](https://github.com/jhy/jsoup) | Reading web pages | [MIT](https://github.com/jhy/jsoup/blob/master/LICENSE) |
| [JGit](https://github.com/eclipse-jgit/jgit) | Git | [EDL-1.0 (BSD-3-Clause)](https://www.eclipse.org/org/documents/edl-v10.php) |
| [SLF4J](https://github.com/qos-ch/slf4j) | Needed by JGit | [MIT](https://github.com/qos-ch/slf4j/blob/master/LICENSE.txt) |
| [XZ for Java](https://github.com/tukaani-project/xz-java) | Unpacking archives | [0BSD](https://github.com/tukaani-project/xz-java/blob/master/COPYING) |
| [Google Play services](https://developers.google.com/android/guides/setup) | Google sign-in | [Android SDK licence](https://developer.android.com/studio/terms), not open source |
| [Shizuku API](https://github.com/RikkaApps/Shizuku-API) | Optional automatic permissions | [MIT](https://github.com/RikkaApps/Shizuku-API/blob/master/LICENSE) |

</details>

<details>
<summary><b>🖥️ Shell packages</b></summary>

<br>

| Project | Used for | Licence |
| --- | --- | --- |
| [Termux packages](https://github.com/termux/termux-packages) | Linux tools, downloaded when needed and not part of the APK | [Each package has its own](https://github.com/termux/termux-packages/blob/master/LICENSE.md) |

</details>

<details>
<summary><b>💡 Ideas and design</b></summary>

<br>

| Project | Used for | Licence |
| --- | --- | --- |
| [DroidDeck](https://github.com/Droid-Deck/DroidDeck) | The approach to idle memory, and the visual style | [GPL-3.0](https://github.com/Droid-Deck/DroidDeck/blob/main/LICENSE) |
| [FastWan 2.2 GGUF](https://huggingface.co/PatiPix/FastWan2.2-TI2V-5B-GGUF) by PatiPix and [taew2_2](https://huggingface.co/Kijai/WanVideo_comfy) by Kijai | The files of the FastWan 2.2 video model, downloaded when chosen | [Apache-2.0](https://huggingface.co/FastVideo/FastWan2.2-TI2V-5B-FullAttn-Diffusers) |
| [FastVideo](https://github.com/hao-ai-lab/FastVideo) | The noise levels that FastWan video models need | [Apache-2.0](https://github.com/hao-ai-lab/FastVideo/blob/main/LICENSE) |
| [Superpowers](https://github.com/obra/superpowers) by Jesse Vincent | Ideas in the debugging, testing and planning skills | [MIT](https://github.com/obra/superpowers/blob/main/LICENSE) |
| [Agent Skills](https://github.com/anthropics/skills) | The `SKILL.md` format and ideas in the web design skill | [Apache-2.0](https://github.com/anthropics/skills) |

</details>

---

## ☕ Support

If VibeCoder saves you some time, you can [buy me a coffee through PayPal](https://paypal.me/MaxJividen).

## ⚖️ Licence

VibeCoder is free software under the [GNU General Public License v3.0](LICENSE). The parts listed under [Credits](#-credits) keep
their own licences.

Product names belong to their owners. VibeCoder isn't affiliated with or endorsed by any of them.
