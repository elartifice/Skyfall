# Skyfall

On-device Android phone agent that controls apps by voice or text, using an Accessibility service and local Gemma 4 E2B. Private by default. An optional cloud vision model is a fallback only.

![Demo](docs/skyfall-demo.gif)

## What it does

You say or type a command. Skyfall reads the accessibility tree and taps, types, scrolls, goes back, or opens an app. The status pill at the top of the screen shows the step it is on. A write (any typed text, or a tap labeled Send, Delete, Pay, Confirm, or Submit) waits five seconds on that pill so you can cancel it.

The short demo under `docs/` is the fast path on an emulator: a command to set a 7:15 alarm, the Clock screen after that alarm exists, and a command to open Bluetooth settings. Idle gaps were cut. See [Demo notes](#demo-notes).

## How it works

```
utterance
  -> split on "and then" / "then" / "and tap|open|scroll|..."
  -> each clause
       obvious?  fast-path   tap / scroll / type / back / openApp
       pixels?    vlm-fallback   only if you saved an API key
       else       gemma-4-e2b    one tool call, thinking off
write action (type, or a tap labeled Send / Delete / Pay / Confirm / Submit)
  -> 5 second countdown on the status pill
  -> Cancel does nothing
```

Tool arguments stay small: `tap(nodeId)`, `scroll(direction)`, `type(nodeId, text)`, `back()`, `openApp(name)`, `answer(text)`.

The fast path matches open, tap, type, scroll, and back against the accessibility tree before any model runs. After a clause succeeds it waits briefly for the next screen, outside the two-second fast-path budget. `AgentModelBackend` is the seam for another runtime. The fast path, the write-action safeguard, and the benchmark do not know about LiteRT.

The model is not in the APK. CPU is the default: Mali-G715 on Tensor G3 has corrupted digits and punctuation in LiteRT-LM JSON. Thinking is off. Context is capped at 2048 tokens so the 2.5 GB weights fit a 12 GB phone.

## Status

Experimental. The demo is the deterministic fast path on an emulator, not a phone, and not the on-device model. Loading Gemma and measuring the two-second bar still has to happen on a device that has the weights. That benchmark is pending.

## Quick start

Java 17+ and Android SDK 35. LiteRT-LM 0.21.0 is Java 25 bytecode, so the build uses Android Gradle Plugin 9.5.3 and Gradle 9.6, whose D8 can dex it. Compose stays on the 2026.06 BOM, which still compiles against SDK 35.

```bash
export ANDROID_HOME="$HOME/android-sdk"   # or your SDK path
./gradlew testDebugUnitTest assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

A debug APK is signed with the machine that built it, so a later build from another machine will not install over it. Release builds share one key. See [Updates](#updates).

The first launch is a short setup: turn on accessibility, allow the microphone, and download the model. Skip lands in the chat. Enable the service from **Settings** with **Turn on Skyfall**, then allow **Skyfall** in Accessibility settings. The status pill appears at the top of the screen.

`adb shell am start -n dev.skyfall/.ui.MainActivity --es command 'Open Clock and tap Add alarm'` fills the chat composer. That is there because some emulator IMEs drop characters from `adb input text`.

### Download Gemma 4 E2B

On the phone, open **Settings**. While the model is missing, tap **Download model** (about 2.5 GB; the screen says to use Wi-Fi) or **Import from file** for a `.litertlm` already on the device. A file under 100 MB is rejected, then Skyfall loads the file from the path below. The commands here are the computer-side alternative.

Accept the Gemma license on Hugging Face, then download `gemma-4-E2B-it.litertlm` from [`litert-community/gemma-4-E2B-it-litert-lm`](https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm) (about 2.5 GB):

```bash
pip install -U huggingface_hub
huggingface-cli download litert-community/gemma-4-E2B-it-litert-lm \
  gemma-4-E2B-it.litertlm --local-dir .
```

Or, with a token:

```bash
curl -L -H "Authorization: Bearer $HF_TOKEN" \
  -o gemma-4-E2B-it.litertlm \
  https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm
```

The app loads `getExternalFilesDir(null)/models/gemma-4-E2B-it.litertlm`:

```text
/sdcard/Android/data/dev.skyfall/files/models/gemma-4-E2B-it.litertlm
```

Install and launch the app once so the directory exists, then:

```bash
adb shell mkdir -p /sdcard/Android/data/dev.skyfall/files/models
adb push gemma-4-E2B-it.litertlm /sdcard/Android/data/dev.skyfall/files/models/gemma-4-E2B-it.litertlm
```

Android 14+ often rejects `adb push` into `Android/data`. The debug build also accepts the same file name under the app's internal files dir. Pipe it in as the app user (the shell can read `/data/local/tmp`; the app user can write its own files):

```bash
adb push gemma-4-E2B-it.litertlm /data/local/tmp/gemma-4-E2B-it.litertlm
adb shell run-as dev.skyfall mkdir -p files/models
adb shell "cat /data/local/tmp/gemma-4-E2B-it.litertlm | run-as dev.skyfall sh -c 'cat > files/models/gemma-4-E2B-it.litertlm'"
```

A file under 100 MB is treated as a truncated download. Reopen Skyfall. The model row should leave "missing" and warm for a few seconds. The accessibility service keeps the process, and the engine, alive.

## Demo notes

Recorded on an API 35 Google APIs emulator (`sdk_gphone64_x86_64`, 720×1280) with no KVM, so the emulator is on TCG and SwiftShader. The clip is the emulator window plus one Clock framebuffer still, from the control screen this branch's chat composer replaces. `adb shell screenrecord` captured the Skyfall UI earlier in the session, then started returning zero frames, so the file in `docs/` is not a single `screenrecord` take.

What the file shows, in order:

1. Skyfall with the command `Open Clock and tap Add alarm and tap 7 and tap 15 and tap OK`, Accessibility on, fast path idle.
2. Clock's alarm list after that command had run: 8:30 AM, 9:00 AM, and **7:15 PM**. The picker uses the device's current AM/PM. The emulator was in the afternoon, so 7:15 landed as PM. This frame is a real `screencap` of Clock. The emulator window did not composite Clock's surface during the window recording, which is why it is a still.
3. Skyfall with the command `Open Settings and tap Connected devices and tap Connection preferences and tap Bluetooth and tap Use Bluetooth`.

Idle time between those shots was removed. The caption on the video says so. Nothing was sped up past cutting those gaps.

What this pass did not capture:

- The Bluetooth switch actually flipping. The command is the fast-path route (Settings → Connected devices → Connection preferences → Bluetooth → Use Bluetooth). The settings UI was not in the recording before the display pipeline stopped producing frames.
- A post being composed. The X app (ARM, via the emulator's native bridge) and Chrome on x.com both stopped on the logged-out welcome or a blank page. `ComposerActivity`, `twitter://post`, and `https://x.com/intent/tweet` did not show a compose box. A username field was not used as a substitute. Gemma weights were not loaded.

The pass/kill bar for the five benchmark commands is in [SPEC.md](SPEC.md).

## Benchmark

Open **Settings**, then **Advanced**. Run all five, in order, with the phone unlocked:

| # | Utterance | Pass |
| --- | --- | --- |
| 1 | Open Settings and tap Network & internet | fast path, each step under 2s |
| 2 | Scroll down and then scroll up | fast path, each step under 2s |
| 3 | Open Clock and tap Alarm | fast path, each step under 2s |
| 4 | Go back | fast path, under 2s |
| 5 | What is on this screen? | non-empty answer from Gemma, or from the vision model if the tree is empty and a key is set |

The log line for each step is `path`, `ttft`, `total ms`, and pass/fail. Paths are `fast-path`, `gemma-4-e2b`, and `vlm-fallback`. **Copy JSON** writes `benchmark/last-run.json` under the app's external files dir and copies the same text.

### CPU vs GPU JSON self-test

In **Settings → Advanced**, run **JSON self-test** on CPU. Switch to GPU in **Settings** (the engine reloads) and run it again. Each of the five prompts must come back as valid tool JSON. If GPU fails validity or mangles digits, stay on CPU.

## Vision fallback

In **Settings**, pick Gemini or an OpenAI-compatible endpoint, paste a key, and optionally set the model and base URL. The key is stored in app preferences and is not logged. Vision runs only when the accessibility tree is too thin to answer, or the question is about color, a photo, or an image. Screenshot calls use the accessibility service.

## What this repo checks without a phone

```bash
./gradlew testDebugUnitTest assembleDebug
```

Unit tests cover UI-tree compaction, fast-path routing (including the five commands, without calling a model), the tool-call JSON parser, the write-action detector, the benchmark judge, speech-recognizer error text, the status-pill position (so it stays off the back-gesture edges), and the release version check (versionCode comparison and GitHub release JSON). Loading Gemma and measuring the 2 second bar happens on the Pixel.

## Accessibility button and continuous voice

Tap the status pill, or the system accessibility button, to start listening from any app. Tap either one again to stop. The button keeps listening after each command until you say stop or para, tap Stop, or stay quiet for about 30 seconds. While you speak, the pill shows the recognizer's partial text under the state chip and grows with it, up to three lines and about 80% of the screen, still clear of the side edges. The final text stays for about two seconds while the command runs, then the pill shrinks back to the chip. The same text appears in the chat composer. Drag the pill to move it. × hides it until the accessibility button is pressed again. The service label is Skyfall. The pill sits below the status bar, clear of the left and right screen edges, and does not take key focus, so the back gesture still goes to the app behind it.

On a Pixel: Settings → Accessibility → Skyfall, and turn the shortcut on as **Accessibility button**. After this update, turn Skyfall off and on once so the service label is read. The button is the person-shaped icon at the bottom of the screen. The same shortcut screen can use **Hold volume keys** or the accessibility gesture instead. Allow the microphone when Skyfall asks. Android 14 and 15 only let a background app open the mic after a microphone foreground service is started while Skyfall itself is on screen, so the first listen from another app may bring Skyfall forward for a moment, start that service, and return. That service does not record audio itself. Speech uses the on-device recognizer when it returns words, and otherwise the default recognizer. Errors show on the pill in plain words.

"Open Bluetooth settings" (and the same shape for Wi-Fi, network, display, sound, battery, and location) opens that Settings screen directly. If a fast-path action fails, that step is handed to Gemma.

## Updates

GitHub Actions (push to `main`, or **Run workflow**) runs the unit tests, signs a release APK, and publishes a GitHub Release. The tag is the versionCode. The workflow checks out full history and sets `SKYFALL_VERSION_CODE` from `git rev-list --count HEAD`, so the number is the commit count of the built commit and is the same on a local build of that commit. A build on a feature branch uses the `origin/main` count plus one, which matches the squash-merge commit on main. `SKYFALL_VERSION_NAME` defaults to `0.1.<versionCode>`.

Signing uses three repository secrets. The alias inside the keystore is `skyfall`. Without the secrets, a local release build is signed with the debug key. Do not commit the keystore or the passwords.

- `SKYFALL_KEYSTORE_BASE64`
- `SKYFALL_KEYSTORE_PASSWORD`
- `SKYFALL_KEY_PASSWORD`

On launch, and from **Check for updates** in Settings, the app calls `GET /repos/elartifice/Skyfall/releases/latest` with no token. Offline and rate limits stay quiet on that automatic check. A newer versionCode shows an **Update available** banner and **Update to vX**. The APK is downloaded into the app cache and installed with PackageInstaller. If Skyfall is not allowed to install unknown apps, the button opens that Settings screen first.

The Gemma file at `getExternalFilesDir()/models/gemma-4-E2B-it.litertlm` is not part of the update. The download path is the cache file `skyfall-update.apk`.

The first release-signed install cannot replace a debug-signed one:

1. Uninstall Skyfall. This deletes the downloaded model.
2. Install the release APK, and allow Skyfall under **Install unknown apps**.
3. Turn the accessibility service back on, and download the model again.

Later updates install from the button and leave the model in place.

## License

Code is MIT. `gemma-4-E2B-it.litertlm` is Gemma, under Google's Gemma license, and is not redistributed here.
