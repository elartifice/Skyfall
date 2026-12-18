# Skyfall review: why it is unreliable, and what this branch changes

Branch `review/claude-fable`, seven commits on top of `fdd3374` (release 7). Written 2026-12-18.

## Summary

Release 7 fails for structural reasons, not because of the model's size. It decides what to do before it looks at the screen, does each thing once, and never checks that anything happened. Its deterministic path only launches apps, so every other phrasing goes to a model that is asked to write a JSON tool call at about 5 tokens per second.

This branch replaces that with a loop: parse the command into typed steps, then for each step look at the screen, ground the step on what is there, act, and wait for the screen to change. The model is no longer asked to write JSON. It picks one line from a numbered list, and only when the deterministic path cannot settle the step.

**What is verified, and what is not:**

- `./gradlew testDebugUnitTest assembleDebug` passes: 137 tests, 0 failures, debug APK built. Each of the six code commits also passes on its own.
- Every command in the release 7 failure list now produces the right action in a replay test, with no model call.
- **Nothing on this branch has run on a phone.** The screens the tests replay were written by hand from each app's layout. They are not recordings. Real resource ids and labels may differ, and four runtime behaviours (listed under [Risks](#6-risks)) can only be confirmed on the Pixel.

So this branch does not show that the experiment passes. It shows the logic is right on plausible screens, and it gives a short path from a failure on the phone to a failing test.

Two inputs I was pointed to could not be read: the research file under `/cursor/stores/...` does not exist in this environment, and access to huggingface.co was denied. The model figures below are the ones quoted in the brief. I did not check them, and I did not see any model card.

---

## 1. Ranked root causes

File and line references are to release 7 (`git show fdd3374:<path>`).

### 1. The agent decides before it looks, acts once, and never checks

- `agent/SkyfallAgent.kt:33-57`: the utterance is split into clauses and each clause gets exactly one action. There is no second look after an action.
- `SkyfallAgent.kt:54-56` and `:61-68`: the only wait is after `openApp`, and it waits until the *fast path* can match the next clause, for at most 2 seconds. A step that needs the model gets no wait at all.
- `SkyfallAgent.kt:85-101`: the model path returns one action and the step is over.

**Explains:** "write a post on X saying how amazing Skyfall is" opened X and stopped. One clause, one action, done. Nothing in the design could have pressed compose and then typed.

### 2. The deterministic path only launches apps

- `core/FastPath.kt:69-74`: "open &lt;anything&gt;" becomes `OpenApp(name)` without a look at the screen. Inside Clock, "open stopwatch" looks for an app called Stopwatch, fails, and falls to the model (`SkyfallAgent.kt:47-48`). The same happens to "open world clock", "open timers" and "open Mark's chat".
- `FastPath.kt:76-84`: typing needs "into/in/on &lt;field&gt;" (`:78` returns null without it), so "type how are you" goes to the model. The same code reads "write a post on X saying how amazing Skyfall is" as: type the text `a post` into a field named `X saying how amazing Skyfall is`.
- There is no pattern for "send". "send message" goes to the model, which typed it.
- `FastPath.kt:118-127`: label scoring cannot match "world clock" to a tab labelled Clock, "timers" to Timer, or "Mark" to Marc.

**Explains:** every Clock tab failure, the chat that would not open, "send message" typed as text, and why only "open &lt;app&gt;" met the 2 second bar.

### 3. The model is asked for the slowest and least reliable kind of output

- `core/RouterPrompt.kt:5-14` and `model/LiteRtLmBackend.kt:189`: a 2B model must produce a JSON tool call, forced with `ToolChoice.Required`. If that turn throws, a second full turn runs (`:149-167`).
- `LiteRtLmBackend.kt:151`: a new conversation per call, so the whole prompt is prefilled every time.
- `core/Models.kt:11-15`: 256 output tokens allowed, temperature 0.2, top-k 8. A routing decision does not need sampling.
- A tool call is about 20 tokens. At the roughly 4.9 tokens per second decode quoted for this phone, that is about 4 seconds before any prefill. This fits the 4 to 10 seconds observed.
- `core/UiTreeCompactor.kt:4,32`: the tree is cut at 48 nodes in depth-first order. On a chat or a feed the bottom of the screen is cut first, and that is where Send, the compose button and the tab bar are. The raw walk stops at 400 nodes (`access/SkyfallAccessibilityService.kt:281`).
- `UiTreeCompactor.kt:69`: each line is `[id] ClassName | label | flags`. Class names cost tokens and tell the model little.
- `SkyfallAgent.kt:114-116`: for a question, any free text from the model is shown as the answer. Nothing checks it against the screen.

**Explains:** Gemma at 0/7 and about 1/6, 4 to 10 seconds per call, and the exposure to invented answers.

### 4. Actions are not verified

- `SkyfallAccessibilityService.kt:152-164`: `type` does not check that the node is editable and does not read the text back. It reports whatever `ACTION_SET_TEXT` returned.
- `core/WriteActionSafeguard.kt:12`: every `Type` is held for 5 seconds. The tree was captured before the hold (`SkyfallAgent.kt:37`) and is used after it (`:174`), with no check that it is still the screen.
- `SkyfallAccessibilityService.kt:130-147`: a tap that does not land on the node or its parents fails. There is no gesture fallback.

**Explains:** "type how are you" showed Confirm and typed nothing. Either the model chose a node that is not a field, or the field's handle was stale after 5 seconds. The code cannot tell which, and reports neither.

### 5. Listening gives up on the first error, and causes that error itself

- `core/SpeechErrors.kt:28`: `retryWithDefault` is true for every error code, including "no match" and "speech timeout".
- `voice/SkyfallVoice.kt:228-231`: so the first quiet moment on the on-device recognizer swaps it for the default one for the rest of the session, before the silence branch at `:232` is reached.
- `SkyfallVoice.kt:252` and `:240`: the next session starts in the same main-loop turn that destroyed the old recognizer. That is the usual cause of "recognizer busy" and "client error".
- `SkyfallVoice.kt:243`: any error that is not silence ends listening.

**Explains, as far as code can:** "click send" failed at once with "No words recognized." and listening died. That message is the no-match error. It triggers the swap at `:228`, and the new recognizer starts immediately. If its first error is anything but silence (busy and client errors are likely straight after a recognizer is destroyed), `:243` ends listening. I did not observe this sequence. It is the path through the code that fits the report.

### 6. Three interface faults

- **Flicker.** `runtime/SkyfallRuntime.kt:264-269` launches `MainActivity` on every accessibility-button tap so the microphone service can start, and `:509-512` sends it to the back again.
- **Header under the status bar.** `ui/SkyfallScreen.kt:117` fills the screen with no inset handling, and `targetSdk = 35` makes edge to edge mandatory.
- **Pill over the app.** `access/OverlayPill.kt:268-281` shows the title and Stop button even when idle.

### Smaller findings

- `WriteActionSafeguard.kt:6-8`: the hold list has "send" but not "post", so posting on X would not have been held.
- `SkyfallAccessibilityService.kt:194-199`: every "open" loads the label of every launcher activity up to three times on the main thread.

---

## 2. Design: keep, delete, restructure

**Keep.** The accessibility tree as the primary view of the screen. LiteRT-LM. The 5 second hold as a concept. The pill, the updater, the model downloader. The service's "wait for the launched app's window" logic (`pickRoot`), which is what makes the new waits correct.

**Deleted.** `FastPath`, `RouterPrompt`, `ToolCallParser`, the JSON self-test, the tool-call declarations in the backend, and their tests.

**Restructured.**

```
utterance → CommandParser → steps (what was asked, not how)
for each step:
    look → Resolver → [model, only if that fails] → hold if it sends or posts → act → settle
a failed step ends the command
```

**Is the fast path / model split right?** The idea is right. The line was in the wrong place. Release 7 drew it at "is this an open-app command". It belongs at "can this step be settled from the words and the screen". Drawn there, the deterministic path settles every command in the failure list and 8 of the 10 benchmark decisions (`ModelBenchTest`). The model is left with three jobs: goals the parser does not understand, a named target that is not found by name, and questions about the screen. Send and Post are never given to it.

**Subtraction, honestly.** The brief asks for subtraction and this branch is net positive in production code: +2,433 / −1,095 lines (tests +1,683 / −702, fixtures +238). The loop, the matcher and the checks are new behaviour and I do not think they can be smaller. Two parts are optional and are the first things I would cut: `PointActionFormat` (about 160 lines, parses screenshot-model replies, no runtime uses it yet, present because the brief asked for the skeleton) and `ModelBench` (124 lines, only earns its place if you compare models).

---

## 3. What changed and why

### `b7b02b4` Keep the screen clear of the status bar and the cutout

| File | Change |
|---|---|
| `ui/MainActivity.kt` | `enableEdgeToEdge()` so all Android versions behave the same. |
| `ui/SkyfallScreen.kt` | Root `Box` pads by `WindowInsets.safeDrawing`. |

### `072c2dc` Keep listening through recognizer errors

| File | Change |
|---|---|
| `core/VoiceLoop.kt` | `afterError(code, failures)`: silence listens again; a transient error listens again after a growing pause, up to 4 in a row; anything else stops. |
| `voice/SkyfallVoice.kt` | Uses it. Every new session starts 150 ms after the old recognizer is released. The on-device recognizer is only swapped out before it has produced a word. |
| `VoiceLoopTest.kt` | 4 tests of the policy. |

### `38ea279` Start the microphone without bringing Skyfall to the front

| File | Change |
|---|---|
| `runtime/SkyfallRuntime.kt` | `startCommandVoice` starts the microphone service directly. `onMicServiceFailed` falls back to the old activity round trip and remembers the refusal. |
| `voice/ListeningService.kt` | Started with `startService`, reports success and refusal. `startForegroundService` would turn a refusal into a crash of the process that is also the accessibility service. |

### `9974cc2` Replace the one-shot router with a parse, look, act loop

| File | Change |
|---|---|
| `core/CommandParser.kt` (new) | Utterance → typed steps: open, tap, type, send, scroll, back, settings, question. "write a post on X saying ..." becomes open, start a post, type; it stops before Post. Dictated words are never split or trimmed. |
| `core/NodeMatcher.kt`, `core/Words.kt` (new) | One ranked match of spoken words against labels. Returns nothing on a tie rather than guessing. |
| `core/AppIndex.kt` (new) | App lookup by package, exact label, alias, then nearest. |
| `core/Resolver.kt` (new) | Grounds a step on a screen. "open X": exact app, then on-screen label, then nearest app. |
| `core/ModelFormat.kt` (new) | `TreeSelectFormat` (prompt, per-screen grammar, parser), `PointActionFormat` (screenshot-model replies), `Grounding` (answer words must be on screen). |
| `core/TreeText.kt` (new) | Readable one-node-per-line screen format shared by export, tests and benchmark. |
| `core/ModelBench.kt` (new) | 10 decisions on 7 saved screens; pass is 7 right, each within 3 s. |
| `core/Models.kt` | `Screen` with a stamp; `UiNode` gains resource id, bounds, selected, focused, checked; `TextModel` and `ModelPrompt` replace the Gemma-specific backend interface. 64 output tokens, greedy. |
| `core/UiTreeCompactor.kt` | No cap when reading the screen. The cap (40 lines) applies only to the prompt, by priority instead of tree order. Lines read `[12] button "Send"`. |
| `core/WriteActionSafeguard.kt` | Holds the tap that sends or posts, judged by the control's id and its own label, not by message previews. Preview shows the words: `Send: “how are you”`. `HOLD_TYPING = false`. |
| `core/StandardEval.kt`, `core/LogExport.kt`, `core/RoutingText.kt`, `core/StepPhrase.kt` | Five commands for this design; log carries wait time, raw model reply and the failed screen. |
| `agent/SkyfallAgent.kt` | The loop. Polls up to 4 s while an action lands (8 s after opening an app), presses a compose button again if it opened a menu, checks every model reply before acting. |
| `access/SkyfallAccessibilityService.kt` | `observe()` returns a stamped `Screen`. Tap and type refuse a stale stamp. Type checks the field and reads the text back. Tap falls back to a gesture. App list cached. Walk limit 1,000 nodes. |
| `model/LiteRtLmBackend.kt` | Implements `TextModel`. Regex-constrained output, warm prefix cloned per call, each with a sticky fallback if the runtime refuses. No tool calls. |
| `runtime/SkyfallRuntime.kt` | Wires the above; model benchmark; export writes a `.tree` per failed step; an imported model is labelled by its file name. |
| `prefs/SkyfallPrefs.kt` | `modelLabel`. |
| `ui/SettingsScreen.kt`, `ui/SkyfallScreen.kt`, `ui/UiGallery.kt`, `res/values*/strings.xml` | Model benchmark section replaces the JSON self-test. |
| `assets/screens/*.tree` (new) | Seven hand-written screens: Clock, WhatsApp chat list, chat (empty and with a draft), X home, X compose, Settings. Fictional contacts. |
| Tests | New: `ReplayTest` (19), `AgentTest` (14), `ModelFormatTest` (15), `CommandParserTest` (13), `NodeMatcherTest` (11), `ModelBenchTest` (5), `TreeTextTest` (4), `TestSupport.kt`. Rewritten: `UiTreeCompactorTest`, `WriteActionSafeguardTest`. Removed with their subjects: `FastPathTest`, `ToolCallParserTest`, `AgentRoutingTest`. |

### `77a2a36` Shrink the idle pill to a dot

`access/OverlayPill.kt`, `core/StepPhrase.kt`, `PresentationTest.kt`. Idle with no transcript, the title and Stop button are hidden.

### `a5310fe` Describe the new pipeline in the README and the spec

`README.md`, `SPEC.md`. **The SPEC's pass bar is reworded** to match this design (the hold is on the send tap, not on typing). That is the owner's call, not mine; see Risks.

### The failure list, command by command

All on saved screens, all without a model call, all inside the 2 second budget as the tests measure it.

| Release 7 | This branch | Test in `ReplayTest` |
|---|---|---|
| "open world clock / stopwatch / timers" failed; "open alarms" took 6.2 s | Taps the tab | `clockTabsOpenByNameWithoutAModel`, `clockTabsOpenWhenTheAppSpellsThemTheOtherWay` |
| "open Mark's / Marc's chat" did nothing | Taps the row for Marc | `aChatOpensByTheNameThatWasSaid` |
| "type how are you" showed Confirm, typed nothing | Typed at once into the message field and read back | `typingGoesIntoTheMessageFieldAtOnce` |
| "send message" was typed as text | Taps Send after the 5 s hold showing the words. With no Send button, fails and says so | `sendTapsSendAfterTheCancelWindow`, `sendIsNeverImprovisedWhenThereIsNoSendButton`, `cancellingTheWindowSendsNothing` |
| "click send" failed and killed listening | Same as above; listening survives the error | above, plus `VoiceLoopTest` |
| "write a post on X saying how amazing Skyfall is" only opened X | Opens X, presses New post, types the words, stops before Post | `writingAPostOpensXStartsAPostAndTypesIt` |
| "write a post on x" failed | Opens X and the empty editor | `writingAPostWithNoTextStopsAtTheEmptyEditor` |

---

## 4. Test and build results

Environment: JDK 17.0.19 (Homebrew), `ANDROID_HOME=~/Library/Android/sdk`, AGP 9.5.3, Kotlin 2.3.21, Gradle 9.6.0.

**Baseline, before any change (`fdd3374`):**

```
./gradlew --no-daemon testDebugUnitTest assembleDebug
BUILD SUCCESSFUL in 1m 40s
47 actionable tasks: 47 executed          (68 tests)
```

**Final tree, clean build:**

```
./gradlew --no-daemon clean testDebugUnitTest assembleDebug
BUILD SUCCESSFUL in 18s
48 actionable tasks: 48 executed
```

137 tests, 0 failures, 0 errors, 0 skipped:

| Suite | Tests | | Suite | Tests |
|---|---|---|---|---|
| ReplayTest | 19 | | UiTreeCompactorTest | 10 |
| ModelFormatTest | 15 | | ModelInstallTest | 9 |
| AgentTest | 14 | | WriteActionSafeguardTest | 9 |
| CommandParserTest | 13 | | PresentationTest | 6 |
| NodeMatcherTest | 11 | | ModelBenchTest | 5 |
| GithubReleaseTest | 10 | | PillLayoutTest | 5 |
| TreeTextTest | 4 | | VoiceLoopTest | 4 |
| SpeechErrorsTest | 3 | | | |

`app/build/outputs/apk/debug/app-debug.apk` is built (85 MB). Compiler warnings are the same 6 `recycle()` deprecations and 1 test-rule deprecation that the baseline has.

**Each commit on its own** (checked out in a throwaway worktree, `./gradlew --no-daemon testDebugUnitTest`):

| Commit | Result |
|---|---|
| Keep the screen clear of the status bar | 68 tests, 0 failures |
| Keep listening through recognizer errors | 72 tests, 0 failures |
| Start the microphone without bringing Skyfall to the front | 72 tests, 0 failures |
| Replace the one-shot router | 136 tests, 0 failures |
| Shrink the idle pill to a dot | 137 tests, 0 failures |
| Describe the new pipeline | 137 tests, 0 failures |

The last three were later re-created with a corrected commit message and identical file contents.

**Do the replay tests detect the old behaviour?** I put release 7's rule back into `Resolver` ("open X" always means an app) and ran `ReplayTest`: 5 of 19 failed (both Clock tests, both chat tests, the five live commands). Then I restored the file and confirmed it was byte-identical.

**Not run:** anything on a device or emulator, `lint`, and a release build. There are no instrumented tests in the repo.

---

## 5. Model recommendation

### Short answer

1. **Keep Gemma 4 E2B on LiteRT-LM for now, as a selector, behind the `TextModel` interface.** Not because it is the best model. It is the only one this branch can run today, and the new prompt removes most of what it was bad at. The choice between models is one benchmark run on the Pixel away and should not be made from a desk.
2. **Do not make Sico-GUI-4B the primary model on a Pixel 8 Pro.** I agree with the later research note. The integration design the earlier decision asked for is below anyway, and the parsing half of it is implemented.
3. **Keep the model off the path of the demo commands whatever it is.** That is what moves the experiment from fail to pass. No model choice does.

### Why not a screenshot model as the primary

Figures from the brief's research summary, not checked by me:

- The Tensor G3 has no NPU path for these models. llama.cpp's Vulkan backend is reported slower than CPU on this GPU, and its OpenCL backend targets Adreno.
- A downscaled 576×1280 screenshot is about 720 image tokens. At about 70 tokens per second prefill that is roughly 10 seconds before the model reads the task. The summary's estimate is about 18 s per step with thinking off and about 34 s with thinking and a step summary.
- The kill criterion is latency. A 3 step command at 18 s a step is a minute.
- Sico-GUI-4B scores 54.3 on AndroidWorld against 67.9 for GUI-Owl-1.5-2B at half the size and 72.4 for Holo3.1-4B.
- Its reference harness runs with thinking on. Thinking off is outside what it was evaluated on, so its accuracy there is unknown.

### Why "Gemma with a different prompt" is worth one more try

Release 7 measured Gemma writing JSON from a class-name-heavy, truncated tree. This branch asks a different question:

```
app: WhatsApp · keyboard up
[13] field "how are you" {focused}
[14] button "Attach"
[15] button "Send"
Goal: send the message
→ tap 15
```

- A tap, read or scroll reply is 3 to 8 tokens instead of about 20. At about 4.9 tokens per second that alone saves around 3 seconds. A `type` reply is longer by the words typed.
- Output is constrained to ids that are on the screen (if the runtime honours `ResponseFormat.regex`; unverified).
- The fixed part of the prompt is about 1,100 characters, which I estimate at around 300 tokens. It is prefilled once and cloned (if `clone()` behaves; unverified). The per-screen part was 255 to 636 characters on the seven saved screens, around 70 to 180 tokens.

**My estimate for CPU:** 1 to 2.6 s prefill plus 0.6 to 1.6 s decode, so roughly 2 to 4 s per model step with the warm prefix, and about 4 s more without it. That is at or just over the 3 second line. It is arithmetic on two quoted throughput numbers, not a measurement. The benchmark replaces it with one.

### Candidates, in the order I would test them

| # | Model | Why | What it needs |
|---|---|---|---|
| 1 | Gemma 4 E2B, new prompt, CPU then GPU | Already installed. GPU digit corruption shows up directly as ids that are not on the screen. | Nothing. Run the benchmark twice. |
| 2 | Qwen3.5-2B as `.litertlm` | The summary reports about 460 to 490 tokens per second prefill on LiteRT-LM GPU on a Pixel 8a. If that holds on the 8 Pro, prefill stops mattering. | Import the file in Settings. The benchmark labels results by file name. |
| 3 | Andy-Select v2 2B | Same shape as this branch: pick one numbered candidate. It cannot generate text, which matches the rule here that typed words come from the command. | Its own `ModelFormat` for its prompt, and either a `.litertlm` conversion or a llama.cpp runtime. Use constrained generation, not per-candidate scoring (the summary's 8.7 s per decision used scoring). Evaluated on AndroidControl only, step accuracy 0.655. |
| 4 | GUI-Owl-1.5-2B on downscaled screenshots | For screens with no usable tree: games, canvases, unlabelled web views. | llama.cpp runtime and screenshot fixtures. Slow fallback only. |

**Decision rule** (same as the research note): a model that gets 7 of 10 within 3 s per step becomes the fallback. If none does, ship the deterministic path with the model marked experimental, and say so in the README. That is still an honest demo of four of five commands.

Licences: Qwen3.5-4B-GUI-Edge is CC BY-NC 4.0 per the summary, which rules it out for an MIT repo's default download.

### The model-agnostic interface (implemented)

Two seams, in `core/Models.kt` and `core/ModelFormat.kt`:

```kotlin
interface TextModel {                      // who runs the weights
    val id: String
    val ready: Boolean
    suspend fun generate(prompt: ModelPrompt): ModelOutput
}

interface ModelFormat {                    // what the prompt and the reply look like
    val wantsScreenshot: Boolean
    fun prompt(request: StepRequest, screenshot: ByteArray?): ModelPrompt
    fun parse(raw: String, screen: Screen): Decision   // Act, Done or Invalid
}
```

A runtime and a format vary independently: LiteRT-LM or llama.cpp on one axis; numbered-list, point-and-JSON or Andy-Select on the other. The agent only ever sees a `Decision`, and it applies the same checks to all of them.

### The benchmark mode (implemented for text models)

**Settings → Advanced → Run model benchmark.** Ten goals over seven saved screens go straight to the loaded model. Nothing on the phone is tapped, so every model and backend sees identical input. Each row records pass or fail, the raw reply, TTFT, total ms, prompt and output token counts, and prefill and decode tokens per second. The verdict line applies the 7 of 10 within 3 s rule. **Copy JSON** exports it, tagged with model, backend and which runtime features were active.

To compare screenshot models it needs two additions: a PNG beside each `.tree` (the export could write one with `captureJpeg`), and a second runtime.

### Integrating Sico-GUI-4B (the design that was asked for)

| Question | Answer |
|---|---|
| Runtime | llama.cpp through JNI: `libllama` plus its multimodal library for the `mmproj` projector, `arm64-v8a` only, built by the NDK from a pinned commit. CPU backend, threads pinned to the big and mid cores. Wrap it as `LlamaCppModel : TextModel`. |
| Prefix reuse | Keep the system prompt's KV state and roll back to it after each call. Same idea as the cloned conversation in `LiteRtLmBackend`. |
| Grammar | `ModelPrompt.grammar` is a regex because LiteRT-LM takes one. llama.cpp takes GBNF. The grammars here are small (literals, an id set, a quoted string), so the format should emit both. |
| Download | Generalise `ModelDownloader` from one file to a short manifest (name, URL, minimum size, SHA-256): the GGUF and its `mmproj`. Same folder. I could not confirm file names. |
| Size and quant | If it must be this family on this phone: 4B Q4_K_M (2.74 GB) for accuracy runs, 2B Q4_K_M for anything interactive (AndroidWorld 41.1, so expect it to be wrong more often than right on multi-step tasks). Nothing larger than Q4 fits the time budget. Whether smaller quants hurt coordinate accuracy is a question for the benchmark. |
| Screenshot | `AccessibilityService.takeScreenshot`, which `captureJpeg` already wraps for the cloud fallback at 768 px wide. For a local model scale to 576×1280 (about 720 image tokens against about 3,950 at full size). Hide the pill for the capture. One capture per step; Android rate-limits them. |
| Action schema → executor | Implemented in `PointActionFormat.parse`. `tap(point)` → the node under the point if there is one (`Screen.nodeAt`), else a gesture at the point, which is always held for 5 s because nothing is known about what it hits. `type(text)` → the focused or only field. `scroll(direction)` → `Scroll`. `navigate(back)` → `Back`; home and recents are rejected. `answer(text)` → `Answer`, with the same on-screen check. Points are on the model's 0 to 1000 grid and scaled to the screen. |
| Keep the tree alongside? | **Yes, for code, not for the prompt.** Snapping a point to a node makes taps tolerant of coordinate error, and it is what lets the Send hold, the stale-screen check and the answer check apply to a screenshot model. The tree also decides whether a screenshot model is needed at all. I would not add tree text to the model's prompt: these models were trained on screenshots alone, and it costs tokens. |
| Latency budget | Capture and encode: a fraction of a second (unmeasured). Image and text prefill: about 12 s. Decode of a 25 token action: about 5 s or more, since a 4B model decodes slower than E2B. About 18 s per step with thinking off, in line with the summary. Against a 2 s bar for the fast path this is a fallback with a visible "thinking" state and a working Stop, never the default. |
| Memory | A 4B Q4 model plus projector plus KV cache is over 3 GB resident in a process that must stay alive as the accessibility service. Expect the foreground app to be reclaimed more often. |

**What is implemented of that:** the interface, the screenshot hook on `DevicePort`, the action parser with 5 unit tests, and the agent passing a screenshot when the format asks for one. **What is not:** llama.cpp, the GGUF download, and a run of any kind. The parser's sample replies were written from the brief's description of the output ("reasoning, then one XML-tagged JSON action"), not recorded from the model, and the prompt in `PointActionFormat` is a placeholder until someone can read the model card.

---

## 6. Risks

1. **Nothing here has run on a phone.** This is the main one and the rest follow from it.
2. **The fixtures are reconstructions.** Resource ids such as `entry`, `send`, `composer_write`, `button_tweet` and `tab_menu_stopwatch` come from my knowledge of those apps, not from a capture. Apps rename them. Matching falls back from id to label, but the first run on the Pixel will probably find at least one mismatch.
3. **Three LiteRT-LM behaviours are unverified at runtime.** `ResponseFormat.regex`, `prefillPrefaceOnInit` and `Conversation.clone()`. I checked their signatures against the 0.21.0 AAR with `javap`; I could not check what they do. Each has a fallback that sticks for the session, and the exported log says which were active (`grammar=on|off warm-prefix=on|off`). If both fall back, model steps cost about 4 s more than my estimate.
4. **The quiet microphone start may be refused.** Then the old flicker remains, after one wasted attempt per process. On API 34 and later a refusal should be an exception that the code catches. If instead the pill listens and hears nothing, start `quietMic` as `false` in `SkyfallRuntime`.
5. **Typing is no longer held, and the SPEC now says so.** The hold moved to the tap that sends or posts. I think that is the right rule: typing is reversible and a 5 second pause before every typed word hurts the demo. But it changes the experiment's stated bar. `HOLD_TYPING = true` in `WriteActionSafeguard` restores the old rule; the SPEC edit would need reverting with it.
6. **The Send preview shows the words, not the recipient.** Fuzzy matching accepts "Mark" for "Marc". If two contacts are that close and only one is on screen, the wrong chat opens, and the hold shows `Send: “how are you”` with no name. See next step 3.
7. **Deterministic matching can be confidently wrong.** "open X" prefers an installed app with exactly that name over a label on the screen. Inside an app with a tab called Photos, "open photos" launches the Photos app.
8. **The parser is English.** Send and Post labels include Spanish, and "para" stops listening, but Spanish commands fall to the model.
9. **Stop does not interrupt a model call.** It is checked between steps. A call in flight runs to its end or to the 90 s timeout. Release 7 behaves the same way; this branch did not fix it.
10. **Screen reads run on the main thread.** Up to 1,000 nodes, repeated every 125 ms while waiting. The cost falls on Skyfall's own process (the pill), not on the foreground app, but it is unmeasured.
11. **An empty field's hint is reported as its text.** In an app that shows Send beside an empty field, the hold could read `Send: “Message”`.
12. **Unverified inputs.** The research file was unreadable and huggingface.co was blocked. Every model number here is quoted, and the Sico-GUI prompt format, file names and projector size are unknown to me.
13. **Merge.** The other branch changes the same agent, fast-path, inset and write-flow code. The two will conflict in `SkyfallAgent.kt`, `SkyfallRuntime.kt` and the service. The first three commits here apply to `main` on their own and can be cherry-picked whichever agent design is chosen.

---

## 7. What I would do next, in order

1. **One session on the Pixel.** Run the five commands, speak the failure list, run the model benchmark on CPU then GPU, tap Copy JSON. Every failed step writes its screen to `Android/data/dev.skyfall/files/benchmark/*.tree`. This turns every risk above into a known result, and it is the only way to learn whether the experiment passes.
2. **Replace the fixtures with those recordings.** Scrub names and messages, drop them in `app/src/main/assets/screens`, and fix whatever `ReplayTest` then reports. Correct the ids in `Control` (`CommandParser.kt`) from what the phone shows.
3. **Put the recipient in the Send preview.** Read the chat's toolbar title and show `Send to Marc: “how are you”`. Small change in `WriteActionSafeguard.preview`; closes risk 6.
4. **Settle the microphone path from what the phone did.** If the quiet start works, delete the activity round trip (`launchSelf`, `pendingReturn`, `armActivity`). If it is refused, replace the `MainActivity` bounce with a translucent, animation-free trampoline activity so that path does not flicker either.
5. **Make Stop cancel generation.** Call `Conversation.cancelProcess()` when the run is stopped, not only on timeout.
6. **Pick the model with the benchmark,** in the order of the table above, by the 7 of 10 within 3 s rule.
7. **Separate hint from text** in the tree walk (`hintText`, `isShowingHintText`), so empty fields read as empty.
8. **Move screen reads off the main thread** if step 1 shows the pill stuttering.
9. **Only then, a screenshot runtime,** and only if step 1 shows screens the tree cannot describe. Otherwise delete `PointActionFormat`.
10. **Spanish verbs in the parser,** if the demo is bilingual.
