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

Open Skyfall, tap **Turn on Skyfall**, and allow **Skyfall** in Accessibility settings. The status pill appears at the top of the screen. Type a command and tap **Run**. Voice uses the platform `SpeechRecognizer`.

`adb shell am start -n dev.skyfall/.ui.MainActivity --es command 'Open Clock and tap Add alarm'` fills the command field. That is there because some emulator IMEs drop characters from `adb input text`.

### Download Gemma 4 E2B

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

Recorded on an API 35 Google APIs emulator (`sdk_gphone64_x86_64`, 720×1280) with no KVM, so the emulator is on TCG and SwiftShader. The clip is the emulator window plus one Clock framebuffer still. `adb shell screenrecord` captured the Skyfall UI earlier in the session, then started returning zero frames, so the file in `docs/` is not a single `screenrecord` take.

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

Open the **Benchmark** tab. Run all five, in order, with the phone unlocked:

| # | Utterance | Pass |
| --- | --- | --- |
| 1 | Open Settings and tap Network & internet | fast path, each step under 2s |
| 2 | Scroll down and then scroll up | fast path, each step under 2s |
| 3 | Open Clock and tap Alarm | fast path, each step under 2s |
| 4 | Go back | fast path, under 2s |
| 5 | What is on this screen? | non-empty answer from Gemma, or from the vision model if the tree is empty and a key is set |

The log line for each step is `path`, `ttft`, `total ms`, and pass/fail. Paths are `fast-path`, `gemma-4-e2b`, and `vlm-fallback`. **Copy JSON** writes `benchmark/last-run.json` under the app's external files dir and copies the same text.

### CPU vs GPU JSON self-test

On **Benchmark**, run **JSON self-test** on CPU. Switch to GPU on **Control** (the engine reloads) and run it again. Each of the five prompts must come back as valid tool JSON. If GPU fails validity or mangles digits, stay on CPU.

## Vision fallback

On **Control**, pick Gemini or an OpenAI-compatible endpoint, paste a key, and optionally set the model and base URL. The key is stored in app preferences and is not logged. Vision runs only when the accessibility tree is too thin to answer, or the question is about color, a photo, or an image. Screenshot calls use the accessibility service.

## What this repo checks without a phone

```bash
./gradlew testDebugUnitTest assembleDebug
```

Unit tests cover UI-tree compaction, fast-path routing (including the five commands, without calling a model), the tool-call JSON parser, the write-action detector, and the benchmark judge. Loading Gemma and measuring the 2 second bar happens on a device.

## License

Code is MIT. `gemma-4-E2B-it.litertlm` is Gemma, under Google's Gemma license, and is not redistributed here.
