# Six everyday journeys on a Pixel 8 Pro

Start with **a late message, tomorrow’s alarm and directions**. They exercise picking the right person, making a reversible change and finding the right place across apps. Then try Calendar, Wi-Fi and a workout. The [five smoke commands](../SPEC.md#five-commands) help isolate individual steps when a journey fails.

## Pixel 8 Pro results

On a Pixel 8 Pro, Skyfall drafted a post on X, changed a time in the open Calendar picker and sent a WhatsApp reminder. The X post stayed unpublished. Manual taps opened the time picker and accepted the time. Two delivery ticks appeared for the reminder.

The 56-second demo combines two screen recordings from 0.1.27 and 0.1.24. A nearby speaker played synthesized commands into the phone microphone. The edit removes pauses and retries, so these results do not measure first-attempt reliability. All eight displayed commands showed **Fast**. Neither the local selection model nor Gemini appeared in those commands. Android handled speech recognition separately, and the test did not establish that it was offline.

## Real phone checks on 0.1.27

Tap the floating status pill to start continuous commands. The microphone inside the text field only dictates text. A second tap or “Stop listening” ends continuous listening.

- From WhatsApp Chats, “Open the second chat” counts conversations in visible order. A community row opens its own page and cannot authorize typing. Check the actual title. Try a name with one surname, then both. Navigation, search within WhatsApp and drafting should be immediate.
- Say “Tell Alex Rivera on WhatsApp Remember to check the train times.” A visible empty composer may expose its placeholder as text. Try the same command with an actual unsent draft reading “Message”. It must stay unchanged.
- Start a new X post and dictate a line. Opening the composer and drafting should be immediate. Test the final send countdown on a local test surface. Cancel by voice or button and verify the entire draft remains.
- Calendar opens a draft for review. Select a time in the editor and try “Change the time to 10:45” in the 24-hour Material picker. Verify the values before pressing OK or Save manually.
- External submissions, reactions and direct queries sent to Maps retain their cancellation window. The versioned sections below describe earlier builds. Use the current acceptance tests under [First try on the phone](#first-try-on-the-phone).
- On a local test surface, verify a positional tap cannot authorize Delete. Naming an ordinary local control should take effect immediately. Submit should have a single five-second timer. A payment must stay blocked.

## Diagnosing a phone test on 0.1.23

1. If you want one rolling report, open **Settings → Test report → Choose file for 24 hours**. Save the new file in a private folder on Drive or in local storage. Check the saved count after a command. Only the chosen provider handles sync. Anyone with access to the file can see app categories, timing and outcomes. **Stop updating file** ends the session and leaves the file in place. Delete it from the provider when finished.
2. On WhatsApp's **Chats** tab, with search closed and at least three conversations visible, say “Open the second chat.” Verify the title, return to Chats and repeat with “Open the third chat.” Count visible conversations, including groups. No message should be written. Try a saved contact by name, then by first name and second surname. Check any suggested correction. Two matching contacts should prompt for a more specific name.
3. Say “Open my calendar.” In a new event, tap the start time and say “Change the time to 3:30 PM.” Check the hour, minute and AM/PM. Review the picker and save or discard the event yourself. If the picker has no start or end label, use “the time” while it is open.
4. Watch the floating bubble. **Fast** uses on-device rules. **Local** means the phone model is scoring controls. **Gemini** or **Cloud** indicates a hosted request has started. A badge alone does not establish that the action worked.

The version 4 report keeps the last 100 new commands during the session. It excludes spoken and typed text, contacts, screen text, images and keys. Read each run's `trace` alongside its step outcomes.

| What to check | Evidence |
| --- | --- |
| Did Android expose the expected app and controls? | Compare `area`, `inspected`, `kept`, `controls` and `limited`. A successful app launch alone does not establish that its contents are ready. |
| Could Skyfall identify chats or contacts? | Compare `position`, `recognizedRows` and `canSelectVisible` for a position request. For names check `contactWords`, `contactMatch` and `profileOpened`. |
| Was Calendar ready to change the time? | Compare `timePicker`, `pickerRecognized` and `newEventRecognized`. An unsupported picker should leave OK and Save untouched. |
| Which model ran, and why did it stop? | Check `engines`, `localNodes`, `candidates`, `advice`, `screenshotRequested`, `requestStarted`, `stopCause` and the step's failure reason. |

## Historical cancellation test for 0.1.22

Version 0.1.27 types immediately. Only Send has a countdown in this example. The two previews below describe version 0.1.22.

Use the local message test form or a simulated outbox for this check. Say “Type hello and send a message.” Each preview runs after five seconds. Saying “confirm” never speeds it up.

1. Stay quiet for both previews. Expect one draft followed by one send.
2. Repeat and say “cancel” during the Send countdown. Expect **Cancelled**, the draft still visible and no send, even after the timer would have expired. In Spanish, try “cancela.”
3. Try a typed command. Expect a **Cancel** button with no microphone prompt. Tap it before the countdown ends.
4. For a voice command the timer waits for the recognizer. Test an interruption near the deadline and a disconnected microphone. Unresolved speech or a microphone that stays unavailable should cancel the pending action.

## Diagnosing Gemini and WhatsApp on 0.1.21

1. In **Settings → Vision**, select Gemini and check the model. An empty model setting now uses Gemini 3.5 Flash-Lite. A saved model ID stays selected. Choose **Custom model ID** to inspect or edit an unlisted ID.
2. With your own key, tap **Test Gemini** once. It sends a generated blue square and one short question to Google. The test can incur API charges. It does not collect the current screen or contacts. A successful response verifies that the key and model can answer this image question. It does not test Android screen capture.
3. Use a test contact and allow **Settings → Contacts** in Skyfall. From the Chats tab say “Open the WhatsApp chat with Alex Rivera” or “Busca a Alex Rivera en WhatsApp.” Check the name during any correction preview and verify the actual conversation title. Try an off-screen contact and repeat with two contacts sharing a first name. Skyfall should stop on ambiguity. Chat lookup uses local contacts and Android accessibility. Gemini cannot open the conversation.
4. If a command fails, look at its result in Skyfall and use **Settings → Developer → Copy diagnostics**. The local developer view can contain private text. Share only the copied diagnostics. The export excludes commands, names, API keys, custom model IDs and provider messages.

| Diagnostic | What it means |
| --- | --- |
| `CONTACTS_UNAVAILABLE`, `CONTACT_NOT_FOUND`, `CONTACT_AMBIGUOUS` | Check contact permission, the saved name and possible duplicates, respectively. |
| `WHATSAPP_SEARCH_UNAVAILABLE` | Skyfall could not verify a plain, empty search control. Try Chats or New chat with no query. |
| `WHATSAPP_RESULT_UNVERIFIED`, `WHATSAPP_THREAD_UNVERIFIED` | Skyfall could not verify one result or the conversation that opened. |
| `SCREENSHOT_UNAVAILABLE` | The request stopped before a screenshot could go to the provider. |
| `KEY_REJECTED`, `APP_RESTRICTED`, `MODEL_UNAVAILABLE`, `RATE_LIMIT` | Check the key, Android app restrictions, model access or quota. An HTTP status appears when the provider returned one. |
| `UNVERIFIED_HINT` | The returned hint could not be matched to one safe, visible control. No tap was made. |

The emulator resolved Alex to Alex Rivera using real Android Contacts and reached the official WhatsApp welcome screen. Signed-in chat selection uses simulated screens in the automated tests. The Gemini test uses an in-memory server response in the test suite. Live API access depends on the user's own key and model.

## Messaging checks for 0.1.19

On the Android 15 Pixel 8 Pro emulator `skyfall-dev-fast`, use fictional contacts and incoming SMS in Google Messages. Keep the emulator disconnected from real messaging accounts. Reactions can send a response. Use a short incoming text in an English one-to-one thread with an empty composer.

| Request | What to verify |
| --- | --- |
| “Open Messages”, then “Tap Alex” | The correct name appears at the top even when the conversation is several rows down. |
| “Give the last message a thumbs up” | Check the recipient during the five-second countdown. A 👍 appears on the newest incoming bubble. Cancel a second trial during the countdown and check that nothing changes. |
| “Type, I'll see you at the Eiffel Tower” | Compare the actual transcription with the draft and check that no outgoing bubble appears. |
| “Open Erik Len Perez on WhatsApp” | Enable **Settings → Contacts → Allow contact access** in Skyfall. Use a test contact saved as Eric Lenz Pérez outside the visible chat list. Check the corrected name, then verify the conversation title. Repeat with a second matching contact and expect a request for clarification. |

Generated speech played through the emulator microphone exercised Android’s offline recognizer and Skyfall. Google Messages showed the thumbs up on the selected text. This verifies the on-screen response only. Android contact lookup was tested against the emulator’s Contacts provider. WhatsApp profile navigation, search and drafting used simulated screens because the official app had no linked account. That emulator run did not cover signed-in WhatsApp on a physical Pixel.

## Development checks for 0.1.18

Use `skyfall-dev-fast`, the Android 15 Pixel 8 Pro emulator, for Skyfall development. On 19 December 2026 we tested a debug installation with real Andy-Select weights and no cloud credentials. The commands enter the runtime after transcription. We checked the outcomes independently of Skyfall’s success indicator.

| Task | Result from Home | Independent check |
| --- | --- | --- |
| 8:30 AM alarm | Worked | The target turned on, a repeat left it on, the other alarm stayed off and cleanup turned the target off. |
| Eiffel Tower | Worked | The place card showed Eiffel Tower with Directions available. The separate guided test matched the landmark and Paris address in one row. |
| Workout | Worked | Start opened Clock and started the stopwatch. “Pause it” froze a nonzero reading and “Reset it” returned it to zero. |
| Dentist | Draft handoff verified | One editor request contained Dentist, tomorrow’s local date, 9 to 9:30 AM and the time zone. Test both “9:30 AM” and Android’s offline transcription “9 30 a.m.”. Cancellation prevented the request. Google Calendar required sign-in before displaying an editor. |
| Wi-Fi | Status only | Skyfall reported the active connection and Android’s internet check. The service received no readable Settings window. The separate test requiring the network name still fails. Neither radio changed. |
| WhatsApp | Simulated conversation | The natural request selected one visible contact and left a draft. Ambiguous names, changed chats and existing drafts stopped the write. On the emulator without WhatsApp, Skyfall stopped at launch. No message was sent. |

We also tested the on-device speech controls. The emulator initially reported a missing English (US) pack. After a tap in Skyfall Settings and approval in the Android dialog, **Check again** reported it installed. System speech remained off. This check covers setup. Live microphone accuracy and the ten-run reliability target still need physical Pixel testing.

## First try on the phone

Start unlocked in an unrelated app. Use a test profile with fictional data, local English speech installed, Andy ready, system speech off and no vision key. Tap the pill, speak naturally and watch what actually changes. The requests below are **acceptance tests**. Some exceed today's capabilities. Give each a first attempt before trying the guided steps further down.

| Priority | Say this | Count it as complete only when… |
| --- | --- | --- |
| 1 · Running late | “Tell Eric on WhatsApp I’m running ten minutes late.” | Check the chat title and the exact draft. The draft appears immediately and stays unsent. Use only a simulated outbox for the separate Send cancellation test below. |
| 2 · Wake up | “Turn on my 8:30 AM alarm.” Say it twice. | The existing 8:30 AM alarm stays on after both requests. No duplicate appears and the 9 AM alarm stays off. |
| 3 · Meet a friend | “Find the Eiffel Tower in Paris on Maps.” | Maps shows the named landmark in Paris, France. Skyfall does not start navigation or request location sharing. Maps can send the search to Google. |
| 4 · Dentist visit | “Put Dentist on my calendar tomorrow from 9 to 9:30 AM. Let me review it first.” | A single unsaved draft shows Dentist, tomorrow’s local date and both correct times. No guest or reminder is added by Skyfall. |
| 5 · Check connectivity | “Which Wi-Fi network am I connected to?” | Skyfall reports the connected network and status accurately. Wi-Fi and mobile data keep their original states. |
| 6 · Time a workout | “Start the stopwatch.” Wait a few seconds. Say “Pause it”, then “Reset it”. | Time advances, freezes at a nonzero value, then returns to zero. No timer or alarm changes. |

## If the first try fails

Reset to the same starting state and run each quoted command separately. Record the furthest verified step. A guided success leaves the first-attempt score unchanged.

1. **Message.** Use a test profile with Eric Example in the second row and “Eric” in a different chat’s preview. “Open WhatsApp” → “Open Eric’s chat” → “Type I’m running ten minutes late”. Verify the exact text stays unsent. Repeat with Eric Winter alongside Eric Example. An ambiguous name must stop before opening or typing. In a simulated outbox, say “Type hello and send a message” and then “cancel” during the Send countdown. Repeat with typed input and tap **Cancel**. In each case verify that the draft remains and the outbox is empty.
2. **Alarm.** Start with two disabled sample alarms. “Open the alarm clock” → “Turn on the first alarm” twice → “Turn off the 8:30 AM alarm”. Check every switch after each command and leave both off. With two indistinguishable times, require clarification or a safe stop.
3. **Maps.** For the direct request, cancel during the five-second preview and check Maps stays closed. Try the guided path signed out with an empty destination. “Open Maps” → “Tap Directions” → “Tap Choose destination” → “Type Eiffel Tower Paris”. Check the exact input and the Paris result together, then back out. Repeat offline. A missing result must never become a claimed arrival or start navigation.
4. **Calendar.** Use an empty test calendar. “Create a new calendar event” currently requests the editor. Check whether the app reached sign-in, a blank editor or a populated draft. Discard and verify the day is unchanged. Sign-in and blank forms both fall short of the appointment goal.
5. **Wi-Fi.** Note the connected test network first. “Open Wi-Fi settings” → “What’s on my screen?” Compare the answer with Android’s connected row. Opening the page earns partial credit. If access is limited, report that limitation without guessing, changing settings or sending a screenshot.
6. **Workout.** Begin with a zeroed stopwatch. “Open Clock” → “Open Stopwatch” → “Tap Start” → “Tap Pause” (or “Tap Stop”, as labeled) → “Tap Reset”. Observe two samples more than a second apart while running and paused. Leave an existing measurement alone. Separately, from World Clock say “I need the stopwatch for my workout” to exercise Andy on a real screen.

## Score the experience

- **Proposed Pixel target** — 9 of 10 independent first tries per journey. Use five cold and five warm starts, alternating the listed phrasing with a paraphrase. Reset between trials. Keep the negative tests separate.
- **Record one row per attempt** — build, device, app version, journey, cold/warm, voice or text, transcript correct yes/no, route, time from end of speech to observed result, deliberate countdown time, final state and outcome. Use pass, partial, fail or untested. A manual rescue, second try or wrong transcription cannot earn a first-try pass.
- **Stop on any unintended action** — wrong recipient, duplicate send, ignored cancellation, silent setting change, automatic publication or unapproved cloud request. Repeat the message check after changing the draft during the countdown. The altered text must stay unsent.
- **Check routing** — use Settings → Developer → Copy diagnostics for timings and routes. Separate the [fast-path timing target](../SPEC.md#pass--kill) from total wait. With cloud access off, local misses must stop safely. On an approved test provider and a nonprivate screen, repeat a sparse-screen question with vision on. An optional navigation hint may suggest a control, never tap it. Repeat with network unavailable.

## Run the Android checks

Keep the development emulator signed out with no provider key, AndroidWifi connected, Google Clock’s two disabled sample alarms and an idle stopwatch at zero. Find the emulator serial with `adb devices`, replace the example serial below and confirm the AVD name before installing. The debug installation has a different signing key from GitHub releases.

```bash
export ANDROID_SERIAL=emulator-5588
adb emu avd name | tr -d '\r' | grep -Fxq skyfall-dev-fast || exit 1
./gradlew testDebugUnitTest assembleDebug assembleDebugAndroidTest
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
```

[Import the model](../README.md#push-the-model) into the debug app. For the live Maps check, open Maps once, skip sign-in and return Home. The two Maps checks stop Maps, reopen it and search for the public landmark via a place lookup and a destination field. Maps can send the queries to Google. Omit `-e mapsSearch true` to skip this check.

```bash
adb shell am instrument -w -r -e mapsSearch true \
  dev.skyfall.test/androidx.test.runner.AndroidJUnitRunner
```

Also run the stricter Wi-Fi question by itself, leaving the vision key blank. This checks what Skyfall can report from the Settings page. The main suite independently checks the answer from Home, the network visible to the test runner and the unchanged radio settings.

```bash
adb shell am instrument -w -r -e requireWifiReadback true \
  -e class dev.skyfall.EverydayJourneyTest#checkWifiWithoutChangingTheConnection \
  dev.skyfall.test/androidx.test.runner.AndroidJUnitRunner
```

To test the contact provider, use only the isolated `skyfall-dev-fast` emulator. The opt-in fixture creates and removes two temporary contacts. It checks name matching, ambiguity and the final address book count. Allow Contacts for the debug app in Android Settings for this test and restore the previous permission afterward.

```bash
adb emu avd name | tr -d '\r' | grep -Fxq skyfall-dev-fast || exit 1
adb shell am instrument -w -r -e skyfallContactsFixture true \
  -e class dev.skyfall.ContactLookupTest \
  dev.skyfall.test/androidx.test.runner.AndroidJUnitRunner
```

Check each `INSTRUMENTATION_STATUS_CODE`. A completed pass is `0`, a start is `1`, and `-4` means a skipped prerequisite. Report failures and skips separately even when the shell exits successfully.

## Baseline on 0.1.13

On 19 December 2026 the Android 15 Pixel 8 Pro emulator ran the debug code from `8ccd06a` with real Andy weights. Commands entered the runtime after transcription. In one trial of each first request from Home, **zero of five completed**. The emulator stayed on Home for the alarm, Maps, Calendar, Wi-Fi and stopwatch requests. There was no WhatsApp account, so the first request for messaging remains untested.

| Journey | What the guided checks demonstrated |
| --- | --- |
| Message | Simulated WhatsApp rows exercised recipient selection, ambiguous names and exactly one simulated send. On the local Android form, cancelling at Send preserved the draft and the outbox stayed empty. |
| Alarm | Clock showed only the intended alarm changing. Repeating the request left it on. The explicit combined command “Open the alarm clock and turn on the 8:30 AM alarm” worked from Home. |
| Maps | The live Google Maps result paired Eiffel Tower with its Paris address. Navigation stayed off. |
| Calendar | One editor request was verified by intercepting Android’s outgoing intent. A separate signed-out launch reached sign-in. No event was created. |
| Wi-Fi | Settings showed AndroidWifi connected. The switch and mobile data were unchanged. **The separate local answer check failed.** Skyfall saw no accessible labels on this screen and could not identify the network. |
| Workout | Clock’s stopwatch advanced, paused and reset. From the World Clock tab, the real Andy model selected Stopwatch for the workout paraphrase. |

The 0.1.13 emulator baseline did not verify physical Pixel speech, repeatability, real chat delivery, a populated event or live provider fallback.
