# Skyfall — Experiment #1

## The monkey

A tiny Kotlin Android app can run five real voice commands on a Pixel 8 Pro
(Tensor G3, 12 GB) by stacking three routers and nothing else:

1. A deterministic accessibility fast path for obvious actions, with no model
   in the loop, in under 2 seconds.
2. On-device Gemma 4 E2B (`gemma-4-E2B-it.litertlm`) through LiteRT-LM
   `0.21.0`, thinking off, for one UI-tree step the fast path cannot see.
3. An optional frontier vision model, only when the tree is too thin or the
   question is about pixels, using a key the user typed into local preferences.

If this fails, a bigger shell will not fix it.

## Pass / kill

**Pass**

- `./gradlew testDebugUnitTest assembleDebug` is green.
- The APK does not contain the model. The file is loaded from
  `getExternalFilesDir(null)/models/gemma-4-E2B-it.litertlm`.
- Fast-path commands never call Gemma. Each fast-path step finishes in
  under 2 seconds, not counting the window-settle wait after `openApp`.
- Routing keeps thinking off (`ThinkingConfig(enableThinking = false,
  thinkingTokenBudget = 0)`) and defaults to `Backend.CPU()`.
- Typing, and taps whose label is Send, Delete, Pay, Confirm, or Submit,
  wait 5 seconds on the status pill and do nothing if Cancel is pressed.
- The benchmark records, per step, `fast-path` / `gemma-4-e2b` /
  `vlm-fallback`, TTFT, total ms, and pass/fail, and can export that log.

**Kill**

- The four obvious action commands call the model, miss the target, or
  take 2 seconds or more on the fast path.
- The project does not compile against
  `com.google.ai.edge.litertlm:litertlm-android:0.21.0`.
- GPU is the default, or thinking is left on for routing.
- A write action fires with no cancel window.

The phone run is the real pass. This repo proves the routing, the safeguard,
and a clean debug build. Latency numbers come from the on-device benchmark.

## Five commands

Run them in order on the Pixel. Each action step must be `fast-path` and
under 2 seconds. The question must return a non-empty answer.

| # | Utterance | What "pass" means |
| --- | --- | --- |
| 1 | Open Settings and tap Network & internet | `openApp(Settings)`, then a tap whose label contains "network" |
| 2 | Scroll down and then scroll up | `scroll(down)` then `scroll(up)` |
| 3 | Open Clock and tap Alarm | `openApp(Clock)`, then a tap whose label contains "alarm" |
| 4 | Go back | `back()` |
| 5 | What is on this screen? | `answer` from `gemma-4-e2b`, or from `vlm-fallback` when a key is set and the tree is thin or the question is visual |

A separate 5-prompt JSON self-test (tap, scroll, type, openApp, answer)
records TTFT, total ms, and JSON validity for the selected CPU or GPU
backend. Mali-G715 has corrupted digits and punctuation in LiteRT-LM JSON;
CPU stays the default until that self-test is clean on GPU.

## Architecture

```
utterance
  -> clause split ("and then" / "then" / "and tap|open|scroll|...")
  -> each clause:
       fast path?  -> execute
       else screen question that needs pixels, and a VLM key is set?
                   -> screenshot + HTTP vision model
       else        -> Gemma 4 E2B, one tool call, execute
write action? -> 5s pill countdown -> Cancel aborts
```

Tool schemas stay at one or two arguments: `tap(nodeId)`,
`scroll(direction)`, `type(nodeId, text)`, `back()`, `openApp(name)`,
`answer(text)`.

`AgentModelBackend` is the only thing Gemma-specific. Another backend
(Hexagon, Tensor G5, a fake in tests) implements `complete()` and leaves
the fast path, safeguard, and benchmark alone.

The UI tree sent to the model is a numbered list of actionable rows in
reading order, with a one-line header for the app and the keyboard:

```
App: Clock — Alarm. Keyboard: hidden.
[id] role "label" {state}
```

Class names, packages, and coordinates are not in that list. A list row is
one item. Gemma replies with one line (`tap 2`, `type 5 hello`, `open_app Clock`,
`back`, `scroll down`, `done`, `answer ...`). Tool-call JSON is still accepted.

Context is capped (`maxNumTokens = 2048`, `maxOutputToken = 256`) so the
2.5 GB weights stay usable on 12 GB. Vision and audio towers are not
loaded; pixels go to the optional HTTP client.

## Out of scope

Accounts, onboarding, Play Console, telemetry, bundled weights, a custom
speech model, gesture theaters, and any tool with more than two arguments.
