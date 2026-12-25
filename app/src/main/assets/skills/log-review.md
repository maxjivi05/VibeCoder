---
name: Log review
description: Read a log from an emulator, app, game or build and find out what went wrong.
---
# Reading a log
1. Scan it whole with review_log first. Then read the file around the line numbers that matter.
2. Look at the top: app and version, device, chip, graphics driver, Android version, settings.
3. Find the last step that worked. The fault is usually right after it.
4. Go up from the end to the first real error. Many later errors only follow from it, and warnings repeated from the start are often harmless.
5. Exit codes: 0 fine, 132 bad CPU instruction, 134 the program aborted itself, 137 killed (often memory), 139 crash, 143 told to stop. A log that just stops usually means Android killed the app.
6. PC games on Android run in layers: the app, Wine or Proton, a CPU translator (FEX, Box64), DirectX to Vulkan (DXVK, VKD3D), the GPU driver (Turnip, Mali). Say which layer the error comes from.
   - VK_ERROR_DEVICE_LOST: the GPU hung or its driver crashed. Try another driver or a frame limit.
   - VK_ERROR_OUT_OF_DEVICE_MEMORY or a low memory kill: lower textures and resolution, close other apps.
   - c0000005: the program read a bad address. The module named beside it tells where.
   - "Library X.dll not found": a missing Windows component, such as Visual C++, .NET or DirectX.
7. An unknown error code or message: search the web for its exact text together with the app's name.
Answer in the chat with: what happened and the log line that proves it, why (certain or likely), the fix as numbered steps, and what to send next if it doesn't help. If the log is healthy, say so. Never invent a line, setting or version.
