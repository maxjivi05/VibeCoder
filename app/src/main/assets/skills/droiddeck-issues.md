---
name: DroidDeck issues
description: Known DroidDeck problems by log line, with what they mean and how to fix them.
---
# DroidDeck issues, most common first
Format: **signature** | layer | meaning | user fix | developer note (only if different).
"Options" = swipe up on Steam or Desktop in the app. Fixed versions are app versions.

## Killed by Android or out of memory
- **`session.log` stops with no `== steam exited` line; next `device.txt` shows `com.droiddeck.launcher LOW_MEMORY`** | Android | The system killed DroidDeck to free memory. gamescope may log `compositor closed gamescope's connection` as a side effect. | Close other apps; Settings > Performance: Clear cached apps before a session, Background apps during a session, Graphics memory limit (0.9.0+). Lower textures and resolution in the game. | Pair Wireless debugging so `memory-pressure.log` holds the lmkd record. Check the last `Memory` lines in `app.log`: `gpu` memory cannot be swapped.
- **`Recent process exits` shows reason `OTHER` with `huge`** | Android (vendor) | A phone maker's own killer ended the app when free swap ran low. Seen on REDMAGIC. | Same as above.
- **`== steam exited rc=137`, or a worker `ended: ... low-memory killer`** | Android | Steam or the game got SIGKILL. | Same as above; also check Settings > Overview > Child-process limit.
- **`Trimming phantom processes`** (Android log) | Android | Android's child-process limit killed Linux processes. | Settings > Overview > Child-process limit: turn the limit off.
- **`memory: available N MB and zRAM has no room left`** | session | Compressed swap is full. Fine while `available` is high; a kill is near when it is a few hundred MB. | Lower textures, close apps.
- **`Too many open files`** | runtime | Program ran out of file handles. | Update to 0.9.0+.

## Graphics driver
- **`failed to find physical device`** | gamescope | No usable Vulkan driver. Nothing can start. | Options > Display > Graphics drivers: Auto.
- **`device (chip_id = ...) is unsupported (VK_ERROR_INCOMPATIBLE_DRIVER)`** | Turnip | This driver build does not know the Adreno model. | Graphics drivers: Auto, or a newer pair that lists the GPU. | The chip ID must be added to the driver's device table.
- **`VkResult: -4`, `VK_ERROR_DEVICE_LOST`, `vkWaitSemaphores failed, vr -4`, `DXGI_ERROR_DEVICE_RESET`** | GPU driver | The GPU hung or the driver crashed. Later errors are only results of it. | Turn off Options > Display > Zero-copy presentation; set a Frame limit; change Graphics drivers. App-side recovery came in 0.8.0. | The call that reports the loss is not always the one that caused it. Find the first in time across files.
- **`GPU recovery failed while recreating the Vulkan device`** | compositor | The app could not recover from a lost GPU. | Restart the session. `Vulkan device and retained client buffers recovered` means it did recover.
- **`DD_PRESENT_FAULT`** without a later `presentation recovered` | compositor | Frames cannot be shown. | Zero-copy presentation off, restart.
- **`MESA: error: kbase: timeout on subqueue`** | Mali | GPU work took too long. | Zero-copy off, Frame limit on, use GPU via Mali (Venus).
- **`lost the bridge server while waiting for the reply`** or **`== killed by the system while the session ran`** | MaliBridge | The graphics server process is gone, so all programs lose the GPU. | Free memory and restart. 0.9.0+ says why the session ended. | `status 137` at the end of a normal session is only the shutdown.
- **`== vkbridge: self-test failed`, `no server socket after`, `Mali bridge requested but NOT usable`** | MaliBridge | The bridge did not start. | Restart the device; Graphics drivers: Auto.
- **`== venus: vulkaninfo failed or timed out`** or **`GL through Zink did not start`** | Venus | Drawing may fall back to `llvmpipe` (CPU): very slow. | Graphics drivers: Auto, restart the device.
- **`== vulkan driver: IGNORING ...`** or `[MISSING - falls back to the runtime's own]` in `device.txt` | session | The chosen driver file is missing or bad. | Download it again or pick Auto.
- **`did not get a game running in N tries; restoring the previous drivers`** | app | An automatic new driver failed and was rolled back. | Nothing, if games run now.
- **`vkCreate... Exception 0xc0000005 in Unix call`** | GPU driver | Driver crashed while building a shader or layout. | Update the driver (Auto) or try another pair; try another DXVK. Path of Exile 2's layout crash is fixed in DD-Turnip 1.5.0+.
- **`ZINK: failed to choose pdev`** | driver | OpenGL found no Vulkan driver. | Graphics drivers: Auto.
- **Corrupt picture on Adreno 710, 720 or 722** (no error line) | Turnip | These GPUs need sysmem rendering. | Settings > Performance > Turnip: sysmem rendering on.
- **OpenGL game goes black while sound goes on; `handle_syscall_fault code=c0000005` on the render thread** | Mesa | Seen when GL error checks are skipped. | Settings > Performance > Skip GL error checks: off.

## DirectX layers
- **`No available D3D12 adapter found`** | VKD3D-Proton | The game wants feature level 12_0. Adreno 740 and older reported 11_1. | Update to 0.9.0 with its newest DroidDeck-Proton. Else start the game in DirectX 11 mode.
- **`DXVK: No adapters found`, `Failed to initialize DXVK`** | DXVK | No GPU meets DXVK's needs. | Graphics drivers: Auto; older DXVK in Components for old GPUs.
- **`DxvkKeyedMutex: No fence provided`** with `Exporting semaphores of type 4 not supported` | DXVK | The driver cannot share this picture type; may crash at a video. | Other DXVK or Proton; skip intro videos.
- **`d3dx9_sprite_... stub`** and black or missing 2D | Wine | Wine's own d3dx9 is incomplete. | Components: install the d3dx9 item for that game.

## Steam client
- **`socket creation failed: Operation not permitted`, `CreatePlatformSocket() failed: Operation not permitted`** | Android | Network blocked for the app. | Android App info: allow mobile, Wi-Fi and background data; stop firewall apps.
- **`== steam: the Steam client could not be set up`** with **`curl: (N)`** or **`failed on every CDN`** | network | Steam files did not download. | Other network or hotspot, no VPN or proxy. Without a curl line: free storage, then Options > Steam > Repair Steam client.
- **`asked to restart for an update N times and it is not installing`** | Steam | Update loop. | Repair Steam client.
- **`Timed out waiting for webhelper init`**, often with **`taskset: failed to set pid N's affinity`** | Steam | Steam's interface process never starts; about 2 minutes of waiting. | Update DroidDeck.
- **`== steam exited rc=132`** | Steam/CPU | Illegal instruction. | Options > Steam > Steam client: x86-64 (experimental).
- **`free(): chunks in smallbin corrupted`, then `rc=134`** | Steam | Steam corrupts its own memory while installing a dependency after a EULA. Bug in Steam, not DroidDeck. | Start again; let the dependency finish first.
- **`== steam exited rc=139`** | Steam | Crash. Harmless right after `the app asked for a clean exit`. | Otherwise Repair Steam client.
- **`== steam: port N is held by another app`** | Android | Another app runs a Steam or Linux session. | Close it or restart the device.
- **`== gamescope ended (status 134)`** | gamescope | gamescope aborted first. | Look for the GPU error or an app kill just above.

## Steam game launch stops (`console_log.txt`)
- **`waiting for user response to KickingOtherSession`** | Steam | Account is in a game elsewhere. | Close it there, or Options > Steam > Offline mode.
- **`pendingcloudsessions`** | Steam | Another device has unsynced saves. | Answer Steam's cloud prompt.
- **`waiting for user response to ShowInterstitials`** and no `continues with user response` | Steam | Launch prompt is stuck. | Answer the prompt on screen; else restart the session.
- **last task is `RunningInstallScript`** | Steam/Wine | A bundled installer (for example old .NET) never ends. | Cancel, start again; install the item in Components for the game first.
- **`LaunchApp failed with UpdatingDRM with "55"`** | Steam | Steam could not prepare its DRM copy of the exe. | Start the game once from Desktop mode; seen to help later launches.
- **`IClientUtils::GetSteamRealm returned failure`** | Proton | Proton's Steam library does not match the x86-64 client. | Update to 0.9.0+, or set Steam client back to ARM64.

## Proton, Wine and FEX
- **`run_process Failed to create process ...: 2`**, often with **`could not open working directory`** | Wine | The exe is missing or cannot be read. Usual on shared storage or SD card. | Check the path; grant All files access; test on internal storage. Stale paths after a game moved are handled since 0.7.11. | `PermissionError` on `libraryfolder.vdf` means the folder is visible but its files cannot be read; likely file ownership.
- **`Library X (which is needed by Y) not found`** | Wine | Missing Windows DLL. | Components: install the matching item; verify game files.
- **`Unhandled exception code c0000005` / `EXCEPTION_ACCESS_VIOLATION`** | game | Crash on bad memory. | FEX preset Compatibility, then another Proton, then another DXVK.
- **`Unhandled exception code c0000409`** | game | The program aborted on purpose. The reason is above it. | Fix the earlier error.
- **`Unhandled exception code c000001d`, `Invalid instruction in entry block`** | FEX | FEX could not run some code. | Update Proton and FEX in Components; FEX preset Compatibility.
- **`Failed to find an installed WebView2 runtime`** | Wine | Launcher needs WebView2, which is not provided. | Start the game's own exe if there is one.
- **`RtlpWaitForCriticalSection ... wait timed out`** | Wine | Threads are deadlocked; the game hangs. | Other Wine sync choice in Settings > Performance (droiddeck-esync, droiddeck-fsync first, droiddeck-ntsync), or another Proton.
- **`nodrv_CreateWindow ... no driver could be loaded`** | Wine | No display for the game. | Look for an earlier gamescope or GPU error; restart.
- **`cannot allocate memory in static TLS block`** | runtime | Library cannot load; games fail. | Fixed in 0.8.0: update.
- **`cannot locate symbol "__chk_fail"`** | Bionic | Faulty helper build. | Fixed in 0.8.0: update.
- **`Failed to reserve the virtual address space for the V8 sandbox`** | Bionic | Electron launchers fail. | Fixed in 0.8.0085: update.
- **`wine server failed to run`** | Bionic | Wine's server did not start. | Update to 0.9.0+, or use a normal DroidDeck-Proton.
- **`wmvcore:init_stream Failed to create demuxer`** | Wine | Videos do not play. | Fixed in 0.6.9: update app and runtime.
- **`prefix initialization failed (`** | Proton | The game's Windows folder was not made. | Free storage; Components > Reset game profile; other Proton.
- **`download failed on every source`, `checksum mismatch`, `needs about N GB free`** (droiddeck-proton-extra) | Proton | Proton build not installed. | Other network, or free storage.
- **`droiddeck-fex: x86 Linux programs need`** | FEX | FEX is not there yet. | Start Steam signed in; let FEX and Steam Linux Runtime download.
- **`DROIDDECK_FEX_KERNEL_REJECTED`** | kernel | x86 Linux programs cannot run on this device. | None; use Windows versions of games.

## Anti-cheat
- **`anti-cheat files in ...; ... so this launch stays on ARM64`** | Proton | A needed part (x86-64 DroidDeck-Proton, runtime or FEX) is missing. `running <tool> under FEX` is the good line. | Let downloads finish, start again. Needs 0.8.0+.
- **`Failed to load the anti-cheat module`** | anti-cheat | Easy Anti-Cheat could not load. | Update to 0.9.0+. Some games do not allow Linux at all.
- **`has -insecure in its launch options`** | Steam | VAC servers refuse the game. | Remove `-insecure`.

## Runtime, desktop, stores, network
- **`"event":"runtime.failed"`** | network | Linux runtime download or install failed; see `reason`. | Other network, no VPN; free storage.
- **`Active network none`, `Validated false`, `no IPv4`** (`network.txt`) | network | No internet, a sign-in page, or IPv6 only. | Fix the connection first.
- **`the system bus did not come up`, `session bus did not come up`, `login1 did not start`** | session | A Linux service failed. | Restart; Settings > Overview > Linux runtime > Repair runtime.
- **`Bad system call`, exit 159** | runtime | Android blocked a system call; seen after libc6 was upgraded with apt. | Update to 0.8.0085+; `sudo apt -f install`; Repair runtime.
- **`No space left on device`** (not the `/dev/shm` line) | storage | Storage full. | Storage tab > Clean up.
- **`Battle.net could not access the game folder (error 703)`** | store | Install folder problem. | Update to 0.9.0+, install again.
- **`Remote Play decoding stays off`** | kernel | No video memory heap, so Remote Play never shows. | No setting fixes it.

## Slow, not broken
- **`device.txt` Thermal status SEVERE or higher** | device | Throttled by heat. | Cool it, set a Frame limit.
- **`llvmpipe` as the renderer** | driver | CPU drawing. | Graphics drivers: Auto.
- **rising `xruns=` or `under=`** (`audio.log`) | sound | Audio crackles; CPU is overloaded. A few are normal. | Frame limit, lower settings; try Options > Audio > DirectAudio for games on or off.
