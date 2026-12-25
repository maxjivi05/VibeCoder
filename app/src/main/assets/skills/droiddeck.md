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
Start from the VERDICT and KNOWN PROBLEMS of the log review: they come from checked rules. Answer in the chat, short, without writing a file.
1. What happened, in one or two sentences, with the log line (file and line number) that proves it.
2. Why, marked as certain or likely.
3. The fix as numbered steps, most likely first, with the exact setting names from this guide.
4. What to send next if that doesn't help.
If the review lists several problems, find the one that came first or stopped the launch; the later ones often follow from it. A healthy log is a valid answer: say so.
