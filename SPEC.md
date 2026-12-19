# Skyfall — Experiment #1

## The monkey

A tiny Kotlin Android app can run five real voice commands on a Pixel 8 Pro
(Tensor G3, 12 GB) by stacking three routers and nothing else:

1. A deterministic accessibility fast path for obvious actions, with no model
   in the loop, in under 2 seconds.
2. On-device Andy-Select v2 2B (`andy-select-v2-2b-Q4_K_M.gguf`) through
   llama.cpp on the CPU, for up to five UI-tree steps the fast path cannot see.
3. An optional frontier vision model for sparse screens and visual questions.
   An additional opt-in permits read-only navigation hints on local misses.
   Both require a key from the user.

If this fails, a bigger shell will not fix it.

## Pass / kill

**Pass**

- `./gradlew testDebugUnitTest assembleDebug` is green.
- The APK does not contain the model. The file is loaded from
  `getExternalFilesDir(null)/models/andy-select-v2-2b-Q4_K_M.gguf`.
- Fast-path commands never call Andy. Each fast-path step finishes in
  under 2 seconds, not counting the window-settle wait after `openApp`.
- Andy runs on the CPU (4 threads, arm64 dotprod and i8mm). A pick below
  the published confidence threshold, or `handoff`, does not touch the screen.
- Opening chats, preparing drafts and selecting a time happen immediately.
  Outbound actions such as Send, Submit, Post and reactions wait 5 seconds.
  Cancel aborts the pending action. A changed target or draft stops execution.
  Reject recognized payment controls and model-selected write actions.
- A request to compose a post
  ends at the draft. Publishing requires a separate command.
- Confirm alarm switch state after a change. Leave an already correct alarm alone.
- Never execute a step returned by the vision provider.
- The log records, per step, `fast-path` / `andy-select` /
  `vlm-fallback`, total ms, and pass/fail, and can export that log.

**Kill**

- The four obvious action commands call the model, miss the target, or
  take 2 seconds or more on the fast path.
- The project does not compile the llama.cpp JNI for arm64-v8a.
- Andy is asked to invent the text of a type or a post.
- An outbound action fires with no cancel window.

The phone run is the real pass. This repo proves the routing, the safeguard,
and a clean debug build. Latency numbers come from the on-device benchmark.

## Five commands

Run them in order on the Pixel. Each action step must be `fast-path` and
under 2 seconds of action time, excluding deliberate holds. The question must return a non-empty answer.

| # | Utterance | What "pass" means |
| --- | --- | --- |
| 1 | Open Settings and tap Network & internet | `openApp(Settings)`, then a tap whose label contains "network" |
| 2 | Scroll down and then scroll up | `scroll(down)` then `scroll(up)` |
| 3 | Open Clock and tap Alarm | `openApp(Clock)`, then a tap whose label contains "alarm" |
| 4 | Go back | `back()` |
| 5 | What is on this screen? | Quote visible labels locally. With a saved key, use vision if too few labels are available. |

## Everyday journeys

Also measure [six common phone tasks](docs/critical-user-journeys.md) from outside the target app. Score the first request separately from guided commands. An explicit Google Maps search waits five seconds before handing off the literal query to Maps. Reject chained search commands. Opening an editor or search screen alone cannot prove that the intended result appeared.

## Architecture

```
utterance
  -> clause split ("and then" / "then" / "and tap|open|scroll|...")
  -> each clause:
       read-only?  -> answer locally from labels where possible
       fast path?  -> execute
       else screen question that needs pixels, and a VLM key is set?
                   -> screenshot + HTTP vision model
       else        -> Andy-Select, one scored action, up to 5 steps
       local miss? -> optional navigation hint, no automatic tap
outbound action? -> 5s pill countdown -> recheck target -> execute unless cancelled
```

`ActionModel` scores candidate JSON strings. Another backend implements
`score()` and leaves the fast path and the safeguard alone.

The prompt is the published Andy-Select v2 template: accessibility-tree
lines with class, label, resource id, centre, and flags, then the allowed
actions as compact JSON. Andy picks one of tap, type, scroll, open_app,
back, home, wait, done, or handoff, with a confidence. The text of a type
action is taken from the command.

Context is 4096 tokens. The Q4_K_M file is about 1.3 GB. Pixels go to the
optional HTTP client.

## Out of scope

Account management, Play Console, telemetry, bundled weights, a custom
speech model, payments and automatic execution of cloud suggestions.
