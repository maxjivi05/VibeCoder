---
name: DroidDeck
description: How DroidDeck works, how to read its logs and find out why a game, Steam or the desktop fails, and its dev harness.
---
# DroidDeck in short
DroidDeck is an open-source Android app (`com.droiddeck.launcher`) that runs Steam and PC games on ARM64 phones and handhelds. Launch Steam, a Linux desktop (KDE) or one program.

## Layers and where they log
1. Android app: `app.log`, `events.jsonl`, `device.txt`, `crash.log`
2. App compositor (shows frames): `wayland.log`
3. Linux session script: `session.log`, lines starting `==`
4. gamescope (window manager): `session.log`, `[gamescope]`
5. Steam client: `session.log`, `steam/console_log.txt`
6. Proton/Wine, FEX (x86 on ARM), DXVK/VKD3D (DirectX to Vulkan): `games/.../steam-<appid>.log`
7. GPU driver: Turnip `TU:` on Adreno; Venus or `vkbridge` on Mali
8. Sound: `audio.log` (`DA-Relay`). Network: `network.txt`

Shared zips rename unknown files to `entry-<hash>`. Common ones: 5147e9621fe499bc memory-pressure, ffb619571a69624f graphics-report, edabde6a5061ab6a vkbridge-server, db6eccb769ae9cd0 launch.txt, 2b07472fcc968ba6 console_log, b0b2bc4b1309badd content_log.

## A normal Steam launch, in order
1. `== droiddeck-session ... mode=steam`
2. `== vulkan driver: ...`
3. `vulkan: selecting physical device`
4. `Running compositor on wayland display 'gamescope-0'`
5. `== STEP ... checking the Steam client`, then `Steam client ready`
6. `== session bus up at` (may be missing)
7. `== STEP ... starting the Steam client`
8. `== focused app: 769` (769 = Steam's own screen)
9. `== steam: launching requested game <appid> in the running client`
10. `droiddeck-proton: components: checked`
11. `== focused app: <appid>` (game on screen)
12. `== steam: the app asked for a clean exit`, `== steam exited rc=0`

## How to read a log
1. `device.txt` first: app version, GPU, Android, RAM, drivers, `Recent process exits` (these are about EARLIER sessions).
2. Find the last milestone reached. The fault is right after it.
3. Read up from the end to the first real error. The first `err:` in a Wine log is rarely the cause.
4. Check the exit code: 0 fine; 42 Steam restarts to update; 132 bad CPU instruction; 134 abort; 137 killed (often memory); 139 crash; 143 told to stop; 159 blocked system call. 139 after `the app asked for a clean exit` is harmless.
5. `ended-without-teardown.txt` in the export means the session was killed. Without it, a log with no exit line was only shared while the session still ran.
6. In `console_log.txt`, the last `LaunchApp changed task to X` shows where a game launch stopped.
7. A game crash at the same address every run is a fixed bug; a different one each run suggests timing, memory or driver.
8. Say what the log proves and what is a guess. If nothing matches, say so.

## Looks bad, is harmless
- `Compositor released us but we were not acquired. Oh no.`
- `object '...gameoverlayrenderer.so' from LD_PRELOAD cannot be preloaded`
- `err:nsi`, `err:hid`, `err:wineusb`, `err:openxr`, `err:setupapi`, winebth and tabtip lines
- `virtual_setup_exception nested exception` (usually shutdown noise)
- `Realtime scheduling disabled`, `No CAP_SYS_NICE`
- `lspci`, `wpctl` or `xdg-user-dir: not found`
- `Standalone evaluator returned error code`
- `waiting for user response to ShowInterstitials` if `continues with user response` follows
- `gamescopereaper was killed`, `Broken pipe` at the very end

## What to ask for
Game and store, what was seen and when, whether it ever worked, app version. Then a fresh log: reproduce once, then in-game menu > Session > Report a problem, or Settings > Developer > Latest session logs > Share. For a game crash first turn on Settings > Developer > Game debug logs. For memory kills, pair Wireless debugging first so Android's killer log is included.

## A problem nobody has reported yet
Do not stop at "unknown". Find the layer where it stops, then test it.
| What the user sees | Layer | Look in | Test that splits it |
|---|---|---|---|
| DroidDeck closes or will not open | Android app | `crash.log`, `device.txt` exits | Open it without starting Steam |
| Stuck before Steam shows | Linux runtime, download | last `== STEP` in `session.log` | Start Desktop: same stop means runtime, else Steam |
| Black screen, no menus | gamescope, driver, Steam's UI | `[gamescope]`, `TU:`, `steam/` web logs | Desktop works? Then it is Steam's UI. Both black: driver |
| Game never starts | launch, Proton, FEX | `LaunchApp` lines in `console_log.txt` | Another small Windows game. Also fails: Proton or FEX. Works: this game |
| Game starts, then closes | game, DirectX layer, anti-cheat | `games/.../steam-<appid>.log` | Another Proton, then FEX preset Compatibility |
| Sound but no picture | window focus | `== focused app` | Open the Steam menu and return to the game |
| Wrong colours, holes, flicker | driver, DXVK, VKD3D | `TU:`, DXVK lines | Another graphics driver, then another DXVK |
| Slow | heat, power, FEX, cores, memory | `device.txt`, HUD | Compare one game at 720p with a Frame limit |
| No sound, or crackle | relay, DirectAudio | `audio.log` | DirectAudio for games off |
| Pad or touch wrong | Android input, Steam Input | `app.log` input lines | Same button in Steam's controller test |
| Store, sign-in or download fails | network, that store | `network.txt`, `app.log` | Another network; another store |

Then ask what separates it: every game or one, always or sometimes, since which update or change, and does it work in Desktop mode.
Suggest one change at a time, easy to undo, in this order: update DroidDeck; restart the device; set Graphics drivers to Auto; undo what was changed last; another Proton; FEX preset Compatibility. Say what each result would prove.
FEX preset, Proton, DXVK, VKD3D-Proton and Wine sync are in Components, for all games (Default profile) or for one game. They are not in Settings.
Online, look further with the tools: `github` with repo `Droid-Deck/DroidDeck` reads the files in `docs/` and the source, and `web_research` finds how the game behaves on Linux and Proton. Offline, use this guide and the reports and notes given with it, and say that they may be older than the newest version.

## The dev harness
Two things, for developers and testers:
- **Dev Harness tab** in the app (since 0.7.11). Hidden: Settings > Developer > Show developer tools. It has on-device build tools. In the DroidDeck terminal `tools/agent/setup`, then `dd-lab-build`, builds changed app code and loads it at the next start (Lab builds; not native code).
- **`tools/droiddeckctl`** in the repo: drives the app from a PC over ADB and prints JSON. Pick a device with `--serial`.

Work on any build: `state` (phase, failure code, focused app), `start steam --wait`, `launch <appid> --wait`, `wait focused <appid>`, `focus`, `screenshot`, `pacing --seconds 30`, `thermal`, `quit`, `stop`, `logs latest ./dir`.
Need Settings > Developer > droiddeckctl on: `guest -- <command>`, `env set KEY=VALUE`, `steam status`, `run`.
Exit codes: 0 ok, 2 bad use, 3 ADB, 4 session, 5 timeout, 6 file, 7 debugging tools off.
`tools/droiddeck-scenario <file.json>` repeats a scripted test and saves logs of failed runs.
Use it to repeat a fault, change ONE thing, and compare logs.

## How to answer
Decide in this order:
1. **What did the user say went wrong?** Answer that. Every log also has old, harmless or unrelated errors.
2. **Known reports and fixes** (when given): one about the same game or the same symptom is the best evidence. If its fix is in a newer version than the log's, "update to version X" is step 1.
3. **Verdict and known problems of the scan**: use one only if it explains what the user saw.
4. **Game starts**: did a process start, how long did it run, did its window come to the front? "Window never came to the front" with sound means a focus problem, not a crash.
5. Nothing fits: say plainly that the log does not show the cause, name the most useful next test, and ask for what is missing. That is a good answer; a guess sold as fact is not.

The review already scanned every line: read at most two or three short parts of the log around the lines it names, then answer. The dev harness is for developers; do not send a normal user there.

Good rules:
- The user names an exact error and a report or fix has the same words: that is the answer, even if this log shows something else or came from another try.
- "Killed" with an empty crash log during a heavy game on a phone with 12 GB or less: Android most likely freed memory. Say likely.
- An online game with anti-cheat (Arc Raiders, Helldivers 2 and most online shooters) that starts and then closes or stays black: the anti-cheat is the first suspect, even without a line. It cannot run before 0.8.0. From 0.8.0 use x86-64 DroidDeck-Proton; some games still refuse Linux.
- Two DroidDeck versions behave differently: name the newer fix, not a setting.
- Never advise a new Android kernel, rooting or changing system files.

Do not blame memory, heat, storage or the driver without such a reason. An old app version is a real finding: most reported faults are fixed in later ones.

Write it in the chat, short, without a file:
- **Cause**: one or two sentences, certain or likely, with the log line (file and number) or the report link. Or: "This log does not show the cause", plus what it does rule out.
- **Fix**: at most four numbered steps, most likely first, with exact setting names from this guide. Never name a setting that this guide does not have. Updating comes first when the log's version is old. Only steps that fit this fault.
- **If that doesn't help**: one thing to test or send.
A process that ran a few seconds and ended is a crash or exit of the game, not a kill by Android, unless a line says so.
`ThreadGetProcessExitCode: no such process N - 10` is in nearly every healthy log. The 10 is not a signal or an exit code, and the line does not mean anything was killed.
Little free RAM in `device.txt` is not proof of a memory kill. Offer the memory settings, `Child-process limit` or closing apps only when the scan or a line names a kill.
