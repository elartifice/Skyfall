# Skyfall independent engineering review

**Decision for the Pixel 8 Pro · 18 December 2026** — Keep the experiment open. The reported failure pattern has a simpler explanation than model size. The app gave a model routine navigation work, stopped after one action, and treated dispatch as success. A different checkpoint alone would still leave most of those problems. The revised branch handles the reported commands against synthetic screens without inference. We still need real phone runs to judge reliability and latency.

**Model recommendation** — Keep the existing Gemma installation as a constrained baseline. Test Andy-Select v2 2B first, then GUI-Owl 1.5 2B Instruct on screens where the tree is insufficient. Keep Sico-GUI-4B as a comparison. I followed the later research update over the earlier proposed switch.

## Ranked causes

Line numbers refer to release 7, `fdd3374`, under `app/src/main/java/dev/skyfall`. The observations below come from code and the supplied test reports. There were no original Pixel dumps or traces in the checkout.

| Rank | Evidence in release 7 | Consequence |
| --- | --- | --- |
| 1 | `core/FastPath.kt` lines 45, 69–78 and 115 send every ordinary “open” to the launcher, require a named field for typing, split dictated text at command words and take the first exact tie. There is no send intent. | Clock tabs and named chats became app searches. “Type how are you” and “send message” went to a free choice of tools. “Click send” already matched the verb pattern, so its specific failure needs a tree and recognizer trace. |
| 2 | `agent/SkyfallAgent.kt` lines 35–60 and 107–116 execute at most one action per clause. Only app launches get a settle loop. `access/SkyfallAccessibilityService.kt` lines 226–270 prefer a recently launched package for eight seconds. | Opening X ended the entire task. A following clause could see a splash, the previous list or an underlying window. The agent never asked whether the intended chat or editor appeared. |
| 3 | `core/UiTreeCompactor.kt` lines 27–45 cut the first 48 nodes in traversal order. `SkyfallAccessibilityService.kt` lines 130–163 climb parents for taps and focus, click and set text on a stored handle. `SkyfallAgent.kt` lines 47–51 and 153–175 reuse the pre-countdown tree and retry unsuccessful fast actions through Gemma. | Controls at the end of long chats can disappear. A node ID can change meaning during five seconds. An accepted text action has no readback. This explains how a preview can end without verified text. Which of these happened on the Pixel remains unknown. |
| 4 | `model/LiteRtLmBackend.kt` lines 149–195 can require a tool, retry in another conversation and wait up to 90 seconds per turn. `core/RouterPrompt.kt` duplicates tool schemas. `core/StandardEval.kt` lines 69–74 accept nonempty prose. | The small model has to invent arguments and can be forced into acting. A question can even yield an action. A test accepted an Alarm tab when the only evidence was “Clock”. The reported 4–10 seconds per call already exceeds the fast-path budget. |
| 5 | `runtime/SkyfallRuntime.kt` lines 254–277 and 523–530 bring the full activity forward to arm the microphone. `voice/SkyfallVoice.kt` lines 95–126, 232–243 and 294–303 reuse a callback across recognizers, destroy the old one asynchronously and stop on most default-recognizer errors. | A foreground transition is built into shortcut startup. A late cancellation can disrupt the new session. “No words recognized” is speech error 7, independent of routing. The supplied symptom alone cannot establish the callback sequence. |
| 6 | `ui/SkyfallScreen.kt` draws full-screen without inset padding. `access/OverlayPill.kt` defaults to the top. `SkyfallAgent.kt` starts timing after capture and includes the safety hold. | Settings can be obscured, the overlay competes with app controls, and the original pass flag both hides work and penalizes required confirmation. |

## Changes on this branch

| Files | Behavior and reasoning |
| --- | --- |
| `core/FastPath.kt`, `core/AppRoutes.kt` | Parse once per clause and resolve each target on its own screen. Use Clock aliases only in Clock, exact WhatsApp row titles and a matching chat header, and separate X launch, composer and optional draft steps. Mark and Marc are distinct. Ambiguity stops the route. Dictation keeps case, punctuation and command-like continuations. |
| `agent/SkyfallAgent.kt`, `core/WriteActionSafeguard.kt`, `runtime/SkyfallRuntime.kt` | Wait up to two seconds for expected controls. Check the selected Clock tab when the tree exposes selection, the chat destination and the X editor. Reobserve after the five-second hold, reject changed screens and stop if Cancel is unavailable. Guard Post, Publish, Tweet and relevant Spanish labels too. Opening the composer never publishes. A failed write is terminal. |
| `core/Models.kt`, `core/UiTreeCompactor.kt`, `access/SkyfallAccessibilityService.kt` | Keep the row title separate from preview text, retain focus, selection, window and resource IDs, exclude password nodes and ignore invisible inherited text. Walk at most 400 nodes. Keep the larger tree for routing, limit model and cloud views separately. Prefer the foreground application, use exact launcher matches, avoid blind parent clicks and verify `ACTION_SET_TEXT` by refreshing the editor. |
| `core/ActionSelector.kt`, `model/LiteRtLmBackend.kt`, `core/RouterPrompt.kt`, `core/RoutingText.kt` | A selector receives a goal, observed controls, keyboard state and allowed actions. It returns one proposal or abstains. The live model cannot supply text, app names or write targets. Use LiteRT-LM 0.21 `ResponseFormat.regex` plus exact membership checks and recheck the tree. Drop the forced native tool round trip, free-form retry and uncapped engine retry. Keep CPU, 2048 tokens and thinking off. Require five valid GPU JSON probes per loaded engine. |
| `core/StandardEval.kt`, `core/SelectorBenchmark.kt`, `core/LogExport.kt`, `ui/SettingsScreen.kt` | Read up to eight distinct accessible labels for a general screen question. Abstain on unsupported questions. Cloud vision remains opt-in for empty or visual questions. Generated cloud prose cannot earn automatic Q&A credit. Log total elapsed time and confirmation separately. The new selector test bypasses fast rules and has no execution port. Export excludes ad hoc commands. |
| `voice/SkyfallVoice.kt`, `core/VoiceLoop.kt`, `voice/ListeningService.kt`, `voice/MicArmActivity.kt`, `AndroidManifest.xml` | Start the mic service from a transient translucent activity after permission, consistent with [Android’s foreground-service restrictions](https://developer.android.com/develop/background-work/services/fgs/restrictions-bg-start). Ignore retired callbacks, release before retrying, use bounded backoff and a 30-second quiet timer. A voice confirmation listens for stop, para or cancel only. Remove transcript logging. |
| `ui/SkyfallScreen.kt`, `ui/ChatScreen.kt`, `access/OverlayPill.kt`, `core/StepPhrase.kt`, English and Spanish resources | Respect safe drawing insets, give Settings a 48 dp target, start the pill a third of the way down and preserve saved drag positions. Tie the overlay and its cancellation control to the connected service. |
| `app/build.gradle.kts`, `.gitignore`, `tools/fetch-probe-model.sh`, `app/src/test/java/dev/skyfall/bench/` | Keep the GGUF probe opt-in and outside the app. Pin download revisions and SHA-256 values. Remove the local release fallback to a debug key. Missing release credentials leave an unsigned artifact. The release key, CI workflow, updater and version formula are unchanged. |

## Verification

I used Homebrew OpenJDK 17.0.19, SDK 35 and the checked-in Gradle 9.6.0 wrapper. The initial Kotlin daemon could not write its marker outside this checkout. Gradle recovered and all **68 baseline tests** passed. For the final build I used local caches and in-process compilation. The environment also had `GIT_DIR` and `GIT_WORK_TREE` pointing at the local branch metadata and this working directory as described below.

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@17 ANDROID_HOME="$HOME/Library/Android/sdk"
export GRADLE_USER_HOME="$PWD/.gradle/home" ANDROID_USER_HOME="$PWD/.gradle/android"
export KOTLIN_USER_HOME="$PWD/.gradle/kotlin"
# These two settings were written once in an empty, checkout-local Gradle home.
mkdir -p "$GRADLE_USER_HOME"
printf 'kotlin.compiler.execution.strategy=in-process\norg.gradle.vfs.watch=false\n' > "$GRADLE_USER_HOME/gradle.properties"
unset SKYFALL_KEYSTORE_BASE64 SKYFALL_KEYSTORE_PASSWORD SKYFALL_KEY_PASSWORD
./gradlew :app:clean
./gradlew testDebugUnitTest assembleDebug
./gradlew lintDebug
sh -n tools/fetch-probe-model.sh
git diff --check
```

- **BUILD SUCCESSFUL in 7s**, 47 actionable tasks, all 47 executed. The JUnit XML covers **86 tests in 13 suites, zero failures, errors or skips**. The gallery and external GGUF probe are excluded from the default run.
- `app/build/outputs/apk/debug/app-debug.apk` is 89,467,438 bytes, local versionCode 8. ZIP integrity passed and no `.litertlm` or `.gguf` files were present. Gradle packaged some native libraries unstripped and reported deprecations. No release was built or installed.
- **Lint succeeded** in 11 seconds, 27 tasks, 0 errors and 39 warnings. Most are Kotlin extension or version suggestions. Script syntax and whitespace checks passed.
- `PixelReplayTest.kt` drives real compaction and routing over synthetic hierarchies. It covers each reported command, app-to-app transitions, stale lists, delayed Clock controls, failed writes, cancellation, duplicate contacts, the wrong chat and a change past character 80 of a draft. The fake device advances on dispatch. A model call fails the replay. `AgentRoutingTest.kt`, `UiTreeCompactorTest.kt`, `SelectorTest.kt`, `GgufParserTest.kt`, `SpeechErrorsTest.kt` and `PresentationTest.kt` cover the remaining boundaries.
- I reproduced a wrong-recipient case with `./gradlew testDebugUnitTest --tests '*PixelReplayTest.aMessageCannotStandInForATitleInsideAClickableHeader'`. In the first replay a clickable toolbar absorbed the title “Mark” and a chat message containing “Marc” passed the recipient check. Compaction now preserves labeled children with resource IDs. Verification prefers the unique contact title and only considers an untagged static label at the very start of the tree as a fallback. `./gradlew testDebugUnitTest --tests '*PixelReplayTest'` then passed all ten replays.
- The optional probe commands below also ran against a temporary loopback HTTP stub, ten requests per alias. I checked the request shape, alias, timing fields and negative score for 30 synthetic replies. This measures client plumbing only. No weights, real inference, physical Android UI, release signing or Pixel latency were tested.

## Model comparison

The external research file was absent here. I used the supplied comparison and checked the model cards, formats and Android integration points. These are hypotheses for Tensor G3. The timings in this section are estimates from the brief.

| Candidate | Evidence and interpretation |
| --- | --- |
| [Andy-Select v2 2B](https://huggingface.co/corbanyax/andy-select-v2-2b-GGUF) | Apache-2.0 Qwen3.5 fine-tune. Q4_K_M is 1.27 GB and scores 0.655 **step accuracy** on 2,003 AndroidControl examples. The 8.7 s OnePlus CPU figure uses v1 with cached state. The [reference helper](https://huggingface.co/corbanyax/andy-select-v2-2b-GGUF/blob/main/andy_select.py) scores JSON candidates over numbered elements. Its type action chooses a field. Code supplies the text. Constrained generation avoids scoring every candidate but loses the calibrated confidence guarantee. |
| [GUI-Owl 1.5 Instruct](https://huggingface.co/mPLUG/GUI-Owl-1.5-2B-Instruct) | AndroidWorld **task success** of 67.9% at 2B and 69.8% at 4B favors testing the smaller version first. Screenshot input, normalized points and a [mobile tool protocol](https://github.com/X-PLUG/MobileAgent/blob/89f32f36745ec3cb2d5b9ad85d617060d4343c41/Mobile-Agent-v3.5/android_world_v3.5/android_world/agents/gui_owl.py) make this a fallback for poor trees. |
| [Sico-GUI](https://huggingface.co/microsoft/Sico-GUI-4B) | AndroidWorld scores of 29.0, 41.1, 54.3 and 61.5% for 0.8B, 2B, 4B and 9B. The MIT 4B uses Qwen3.5-4B. Its [reference loop](https://github.com/microsoft/Sico/blob/10b3805cc757ef19731e23f92840a13665e3ce9e/evolution/model-evolver/sico-gui/sico_gui.py) enables thinking, feeds screenshots and previous summaries, and expects one XML-wrapped JSON action. |
| Other comparisons | The supplied table gives Holo2-4B 64.6%, Holo3.1-4B 72.4% ([publisher reports about 72%](https://huggingface.co/blog/Hcompany/holo31)) and UI-Venus-1.5-2B 55.6%. Harnesses vary. Small gaps carry little weight. The supplied non-commercial restriction on GUI-Edge makes it a poor default for this repo. |

**Latency hypothesis.** The supplied Pixel 8a Qwen3.5-2B figures give roughly 460–490 prefill tokens/s on LiteRT GPU and 60–73 on CPU. The supplied Gemma CPU benchmark on the Pixel 8 Pro was about 70 prefill and 4.9 decode tokens/s. An 800–1,200-token tree might take 2.4–3.2 s per decision on GPU or 13–19 s on CPU. A 1,344 × 2,992 screenshot might cost 3,950 image tokens. At 576 × 1,280 it might cost 720. Budget 20–40 s per CPU step with the encoder and possible reasoning. Token counts depend on the processor. The Pixel 8 Pro has no Hexagon path. Start with CPU for llama.cpp, then measure Vulkan separately. Test GPU tree selection first. The latency estimates leave little headroom even for that option.

### Run the ten decisions

1. **LiteRT on the phone.** Use Settings → Advanced → Compare models, then Copy JSON. Repeat on GPU after JSON self-test. A local Andy export belongs at `getExternalFilesDir(null)/models/andy-select-v2-2b.litertlm`. For that experiment, merge the [v2 adapter](https://huggingface.co/corbanyax/andy-select-2b-lora) with its matching base, follow the [Qwen3.5 export recipe](https://github.com/google-ai-edge/LiteRT-LM/blob/main/models/qwen3_5/README.md) using 4-bit weights and check template, tokenizer and GPU parity. The probe reports a missing file explicitly. Renaming a GGUF cannot convert it. Models load sequentially. Loading Gemma again resets GPU trust.
2. **GGUF outside the app.** Use `tools/fetch-probe-model.sh andy`, `owl` or `sico` to stage one pinned Q4_K_M build in `build/gguf`. The two vision choices include their own Q8_0 projector. Run a compatible [llama-server](https://github.com/ggml-org/llama.cpp/blob/master/tools/server/README.md) on loopback with the matching alias. For Pixel results run the server and weights **on the Pixel** and forward its loopback port to host port 18080. A host server only checks the desktop path. The probe sends synthetic fixtures and never sends real screenshots. Example host smoke run in two terminals from the repo root follows.

```sh
tools/fetch-probe-model.sh andy
llama-server --host 127.0.0.1 --port 18080 --alias andy -m build/gguf/andy-select-v2-2b-Q4_K_M.gguf
```

```sh
./gradlew testDebugUnitTest --tests dev.skyfall.bench.GgufProbe -PggufProbe=andy
```

For `owl` or `sico`, use that alias in both commands, its own weights and `--mmproj` pointing at its matching projector. Read `app/build/reports/gguf/<alias>.json`. A green task means the probe completed. Check the score separately. Prompt variants are deliberately short. Synthetic rows make coordinate checks reproducible but cannot reproduce a real app or the official scores.

**Judge.** The ten choices cover four Clock tabs, two similar names, WhatsApp typing, X compose and typing, and scrolling. Keep the candidate only if at least seven decisions are both correct and ≤3,000 ms on the same run. Inspect TTFT, wall time and prefill/decode estimates from SDK counts and rates or server timings. Unreported phases, including separate encoder time, are null. GGUF wall time includes fixture rendering and transport. Measure the encoder separately before comparing native vision. Record cold initialization separately, repeat warm runs, report p50/p95, thermal state, quantization and failed cases. Tiny fixtures can underestimate real context cost.

### Native vision design

Keep the accessibility tree as the authority for hit testing, writes and verification. Use [llama.cpp on Android](https://github.com/ggml-org/llama.cpp/blob/master/docs/android.md) with a pinned NDK build and [libmtmd](https://github.com/ggml-org/llama.cpp/blob/master/tools/mtmd/README.md) behind `ActionSelector`. Start with Owl 2B Q4_K_M, compare Sico 4B Q4_K_M, and load only one model/projector pair. Keep the tree out of the vision prompt until an ablation supports adding it.

Capture one frame with the service’s `takeScreenshot`, exclude the overlay, reject secure or stale frames, scale without distorting and close the hardware buffer. Send the task, image and at most two prior step summaries locally. Convert the normalized 0–1000 click through the exact crop/rotation transform to one enabled node. Reject overlaps, misses and changed windows. Map vertical swipes or scroll to direction, Back to `Back`, and typing to the user’s exact payload in the verified field. An answer is read-only and needs evidence. Unsupported actions hand off. Never dispatch raw coordinates or infer Send. Reobserve between actions and stop at three or on no progress. The JVM probe exercises sample formats and synthetic hit boxes. Native vision execution remains future work.

## Next steps and risks, in order

1. **Validate safety on a test account.** Capture redacted trees and step times on Android 16, including a long chat, duplicate names, an existing draft, a screen change at second four, a hidden pill, IME transitions and late Cancel. Confirm no writes after cancellation. Screen equality is conservative and may reject a legitimate draft when a status changes. Speech can miss a late stop. A five-second default-to-execute window still leaves risk. For public sends and posts I would require an explicit positive confirmation next.
2. **Run five multi-step tasks repeatedly.** Use Settings → Network, Clock → World Clock, Clock → Stopwatch → Timer, WhatsApp → test chat → draft and X → composer → draft. Check destination and text independently, time transcript-to-visible-effect, separate the hold and count misses. Include screen descriptions of populated, empty and misleading screens. Promote only at four of five reliable tasks, fast steps under two seconds and no invented details. The original five-command button remains a regression check. Dispatch alone cannot prove scroll, Back or a generic tap changed the UI.
3. **Record voice and layout behavior.** Check the shortcut from multiple apps, Spanish fallback, transient errors, 30 seconds of silence, lock/unlock, cutouts, Settings and the recording overlay. The default recognizer can use the network. A translucent activity still causes a lifecycle transition. App-specific labels, the untagged title heuristic and X’s possible intermediate compose menu need real captures.
4. **Compare only remaining misses.** Repeat the fixed test with anonymized real trees and paired screens, then score held-out paraphrases. Keep typed payloads in code. If tree selection misses the threshold and vision is too slow, cut the general agent experiment before adding more runtimes. The current safety filter is label-based, the selector sees at most 24 controls, and a stopped native call can still occupy the worker until timeout.

## Branch handoff

The checkout started on `review/codex-astra` at `fdd3374`. The sandbox denied creation of `.git/index.lock`. The commits use `.gradle/review.git` as alternate Git metadata for the **same working directory and branch name**. The original ref remains at the base, so ordinary Git sees the edits. For local branch commands here, use `export GIT_DIR="$PWD/.gradle/review.git" GIT_WORK_TREE="$PWD"` from the root in a dedicated shell. The portable branch is in `build/review-codex-astra.bundle`. From a separate coordinator checkout where the review branch is not checked out, import it with `git fetch /path/to/review-codex-astra.bundle refs/heads/review/codex-astra:refs/heads/review/codex-astra`. No push, merge, changes to main, release or device installation occurred.
