# Fomo Android Controller

Prototype Android companion app for running the Fomo notification workflow mostly inside an Android emulator.

Version 0.6.0 includes an optional bundled CATBOOST paper forecast alongside the
integrated controls from version 0.5.0. See [EPISODE_CATBOOST.md](docs/EPISODE_CATBOOST.md)
for the ready-to-build APK, paper-session reset and limitations.

Version 0.5.0 integrated corrected causal 24-hour training, a locally built calibrated
**paper-only** model, explicit MODEL / RULE_ONLY selection, hard entry limits,
a conservative forecast-versus-cost gate and a latched entry-loss pause.
The paper preset is **market cap < $50,000**, source purchase >= $1,000,
WARN trader guard and a 20% loss pause. The existing sizing ladder remains.
The corrected preset abstained in both retrospective windows; cash preservation
is not evidence of profitable predictions. See [INTEGRATED_PAPER.md](docs/INTEGRATED_PAPER.md)
for results, limitations and Windows device installation instructions.

The trader win-rate guard retains WARN and optional FILTER modes. See
[TRADER_WIN_RATE_GUARD.md](docs/TRADER_WIN_RATE_GUARD.md) for its reference
outcomes and cold-start behavior. That report describes the 0.4 legacy baseline;
use the integrated comparison for the current preset.

Paper positions now have a **24-hour maximum holding period** in DRY_RUN. A
recent matching notification supplies a market-cap valuation; without a fresh
usable quote the paper position is closed at zero proceeds with an explicit
assumed-loss reason. Existing paper positions are included, with no wallet reset.
See [PAPER_EXPIRY.md](docs/PAPER_EXPIRY.md) for timing, valuation and audit details.

## What this branch implements

- Watches Android notifications with NotificationListenerService.
- Accepts only package \`family.fomo.app\`.
- Prefers expanded notification text over regular notification text.
- Parses \`bought\`, \`sold\`, and thesis-only notifications.
- Appends every Fomo bought/sold notification to a raw local recorder before parsing, filtering, or UI automation.
- Preserves Android notification key, ID, tag, post time, capture time, title, normal text, expanded text, selected text, channel/group/category metadata, content-intent presence, and action count.
- Runs the fitted Adaptive Hybrid v2 classifier, ROI regressor, confidence rank,
  fee gate, sizing ladder, and NORMAL/CAUTION/DEFENSIVE controller locally.
- Records every complete de-duplicated BUY as unbiased recursive-learning evidence,
  then resolves it only on the first later matching SELL.
- Loads independently versioned forecast and policy champions only after SHA-256,
  schema, parity-fixture, and sanity validation, with previous/bundled rollback.
- Keeps shadow outcomes for every model top-20% buy, including skipped copies.
- Maintains a separate confirmed/paper position ledger and never routes an
  unowned sell.
- Opens the exact live notification by invoking its own \`contentIntent\`.
- Uses an AccessibilityService to verify that the expected coin is visible after the notification opens.
- Supports OBSERVE, DRY_RUN, and PREPARE modes.
- PREPARE mode can be enabled only after Fomo resource IDs are calibrated.
- Never presses a final Review/Confirm/Submit control.

This is intentionally a reviewable prototype. Start in OBSERVE, then DRY_RUN. Do not use PREPARE until selector calibration is complete.

## Current Tasker parity

The implementation keeps the important behavior of the current Tasker workflow:

- non-Fomo packages are ignored;
- expanded text wins when present;
- bought and sold notifications are parsed;
- every non-trade Fomo notification is cleared immediately, including blank, thesis-only, group-summary, and unrelated notifications;
- bought/sold notifications are cleared only after a matching raw recorder row confirms durable capture;
- selected trades stay live through Fomo page verification and capture, then clear;
- parse, model, expiration, opening, UI, timeout, and other failures remain preserved in the local event log but no longer accumulate in the Android tray;
- the three-minute active-notification sweep is an exception-safe retry path rather than the primary clearing mechanism.

Unlike the existing Tasker-to-Sheets path, execution does not wait for an HTTP request. The local SQLite database is the durable first write.

The listener clears non-trade Fomo notifications as soon as they arrive. For bought/sold notifications, a successful insert into `recorded_notifications` is the durable-read confirmation. Notifications rejected by parsing or the model, filtered trades, OBSERVE-mode trades, expired work, and terminal automation failures clear immediately after that confirmation. A selected trade remains active through Fomo page verification and capture, then clears. The listener also runs an exception-safe recovery sweep when it connects and every three minutes afterward.

## Raw local buy/sell recorder

The controller now keeps two different local views inside `fomo_controller.db`:

- `recorded_notifications` is the append-only raw recorder. Every Fomo notification whose selected text contains the whole word `bought` or `sold` gets a new row before selection rules are applied.
- `events` remains the controller state table. It is keyed by Android notification key because automation state for a live notification is updated over time.

The raw recorder deliberately has no unique constraint on notification key. If Android/Fomo updates the same notification and the listener receives another qualifying callback, that callback is preserved as another raw row instead of replacing history.

A raw row is retained even when optional parsing is incomplete, Adaptive Hybrid
v2 rejects the opportunity, or the controller stays in OBSERVE mode. This keeps
trading decisions downstream from data capture.

From the app dashboard, **Export raw buy/sell CSV** writes the complete recorder history to the app's Documents directory as:

~~~text
fomo_buy_sell_notifications.csv
~~~

Typical emulator path:

~~~text
/sdcard/Android/data/com.dwu.fomocontroller/files/Documents/fomo_buy_sell_notifications.csv
~~~

Pull it to Windows with:

~~~bat
adb pull /sdcard/Android/data/com.dwu.fomocontroller/files/Documents/fomo_buy_sell_notifications.csv .
~~~

The dashboard clear button is intentionally limited to the controller state log. It does not erase the append-only raw recorder.

## Historical/incoming Excel source contract

For the K:P workbook format, the authoritative trade fields are **Excel columns K:P only**:

~~~text
K  selected_text
L  action
M  trader
N  coin
O  market_cap
P  source_amount
~~~

Columns A:J and Q onward are ignored by the historical trade-cycle reader. The K:P headers must match exactly; a shifted or older workbook schema fails closed instead of falling back to the old `Time / Type / Title / Text` parsing path.

Build model-label trade cycles with:

~~~bat
py -3 -m learning.track_trade_cycles path\to\trades.xlsx --sheet Notifications
~~~

The first later sell resolves all earlier buys for the same case-insensitive `trader + coin`. Orphan sells are ignored and unmatched buys remain `open`. The win label is `sell market_cap / buy market_cap - 1`; sell notification dollars may represent a partial sale and cannot establish realized profit. The `profit_usd` field is unavailable. The retained `--pairing` flag has no effect on first-sell labels. Use `--order bottom-to-top` when the worksheet is newest-first, and optionally filter with `--trader` and `--coin`.

The Android raw recorder's `fomo_buy_sell_notifications.csv` is a separate format with timestamps, notification keys, and parsed trade fields. To prepare an **offline** learning experiment from it:

~~~bat
.learning-venv\Scripts\python.exe -m learning.prepare_raw_notifications fomo_buy_sell_notifications.csv local_learning_state\raw_learning.csv
.learning-venv\Scripts\python.exe -m learning.evaluate_notification_retrain local_learning_state\raw_learning.csv --train-before YYYY-MM-DD --validation-start YYYY-MM-DD --test-start YYYY-MM-DD --champion app\src\main\assets\adaptive_hybrid_v2.json.gz
~~~

To train **from scratch** without using the bundled model, omit `--champion`
and add `--output-model local_learning_state\experiments\scratch.json.gz`
and `--model-id scratch_date`. Only rows with exits before `--train-before`
enter the fitted artifact. The next period supplies a fixed top-decile score
cutoff; the test period reports both that forward-usable cutoff and descriptive
top-decile ranking. Do not tune the cutoff or model after seeing test outcomes
and then cite that same test as untouched. The exported artifact is experimental,
not an activated champion. Its `trainedThrough` must precede the holdout.

Preparation deduplicates callbacks and creates **24-hour policy labels for every
mature buy**, including assumed losses when no fresh timeout quote is available.
Recent buys stay pending. Capture times establish availability; source post times
also constrain quote freshness. Trainers reject legacy sell-only exports. Prepare
the raw CSV first, then use that prepared dataset for maintenance and cross-fitting.
The app's separate `copy_learning_opportunities.csv` remains a source-action audit.
K:P workbook rows lack the timestamps needed for this training contract. See
[`docs/RECURSIVE_LEARNING.md`](docs/RECURSIVE_LEARNING.md) for migration and backtests.


## Recursive model improvement

The v0.3 controller preserves Adaptive Hybrid v2 as the bundled generation-0
champion and adds protected local champion/challenger maintenance. Training stays
on Windows; Android performs capture, inference, causal outcome recording,
artifact validation, and atomic activation. New information never directly
overwrites the active model.

Use the **raw notification CSV** to prepare forecast/policy labels, the
recursive-learning export to audit original predictions/source outcomes, and the
execution-calibration export for prepare/confirmation/failure timing. See
`docs/RECURSIVE_LEARNING.md` for the complete training, one-use cohort,
independent policy promotion, staging, and rollback workflow.

## Requirements

Recommended development stack:

- Android Studio Quail 4 / 2026.1.4 Patch 1 or later
- JDK 17
- Android SDK platform 37
- Android emulator with a Google Play system image
- Fomo installed and signed in inside the emulator

The project uses Android Gradle Plugin 9.4.0. Google documents Gradle 9.6.0 and JDK 17 for AGP 9.4.

## Download this branch

Clone only this branch:

~~~bat
git clone --branch main --single-branch https://github.com/dwu388/Copy.git
cd Copy\android-fomo-controller
~~~

Or use GitHub's Download ZIP option while viewing the \`feature/android-fomo-controller\` branch.

## First run

1. Open the \`android-fomo-controller\` folder in Android Studio.
2. Allow Gradle sync to finish.
3. Create a Pixel-style AVD with a Google Play system image.
4. Install Fomo in the emulator and sign in.
5. Confirm a normal Fomo notification arrives and tapping it opens the expected Fomo item.
6. Run this app on the same emulator.
7. In the app, tap **Notification access** and enable Fomo Controller.
8. Tap **Accessibility settings** and enable Fomo Controller.
9. Leave mode on **OBSERVE**.
10. Generate several real Fomo notifications and press **Refresh events**.
11. Confirm the local log matches the title/text/action you expect.
12. Switch to **DRY_RUN**. A qualifying notification should open its exact Fomo destination and stop after verifying the expected coin.

On some Android versions a sideloaded app's accessibility toggle can be blocked by "Restricted settings". If that happens, open the app's Android App Info screen, allow restricted settings, then return to Accessibility.

## Episode CatBoost paper trial

The bundled episode-weighted CatBoost forecast is selected by the paper preset.
It uses Adaptive Hybrid v2 sizing and risk limits with the merged paper safety
controls. See [EPISODE_CATBOOST.md](docs/EPISODE_CATBOOST.md) for installation,
model validation and limits. Existing LEGACY and CORRECTED comparisons remain.

## Adaptive Hybrid v2 defaults

The embedded model is the selected `mild` v2 bundle trained through
`2026-09-22 21:09:30.822000`. Its inputs are trader, log entry market cap, and
log source buy amount. `DuckSoldier` is excluded by the fitted bundle.

The first launch uses the standard fee schedule
`max($0.95, 0.50% × order)` and OBSERVE mode. The dashboard can select the
validated 10%-code schedule `max($0.855, 0.45% × order)` and can change the
120-second maximum event age. Strategy thresholds and sizing are versioned with
the model asset rather than exposed as ad hoc dashboard overrides.

See `docs/ADAPTIVE_HYBRID_V2.md` for the complete controller specification.

## Selector calibration

The project does not guess Fomo's Buy/Sell resource IDs.

Before PREPARE mode can interact with a trade form:

1. Open the relevant Fomo screen manually.
2. From Windows run:

~~~bat
scripts\dump_fomo_ui.bat
~~~

3. Open \`scripts\fomo-ui.xml\`.
4. Find stable resource IDs for:
   - the control that opens the Buy form;
   - the control that opens the Sell form;
   - the amount input field.
5. Put those exact resource IDs into:

~~~text
app/src/main/java/com/dwu/fomocontroller/automation/FomoSelectors.kt
~~~

6. Rebuild and reinstall.
7. Test again in DRY_RUN.
8. Only then try PREPARE.

See \`docs/CALIBRATION.md\`.

## Modes

### OBSERVE

Captures, parses, scores, updates shadow outcomes, and logs. It does not reserve
capital, create copied positions, or open Fomo.

### DRY_RUN

For a qualifying event:

1. retrieves the same live Android notification by notification key;
2. invokes that notification's \`contentIntent\`;
3. waits for Fomo;
4. verifies the parsed coin is visible;
5. captures the verified Fomo page and its accessibility hierarchy (Android 11+);
6. records the selected action in the paper ledger and \`DRY_RUN_VERIFIED\`;
7. performs no Buy/Sell click.

This is the recommended validation mode.

Each selected buy or sell gets one capture after the expected coin is visible.
If opening or verification fails, there is no verified Fomo page to capture.
Screenshot errors are recorded as `SCREENSHOT_FAILED` and do not create a paper
position. PREPARE selector calibration is not needed for this capture.
Images and matching accessibility hierarchy text files are stored in the
app-specific \`Pictures/go_screenshots\` folder. The dashboard event detail
shows the image path or capture error. Copy the folder from an attached device:

~~~powershell
adb -s ZY22L495GB pull /sdcard/Android/data/com.dwu.fomocontroller/files/Pictures/go_screenshots .\go_screenshots
~~~

The text file lists resource IDs, classes, visible text, and descriptions for
selector calibration. A screenshot alone does not expose resource IDs. Paper
buys and sells update only the simulated cash and position ledger.

### Diagnose a dry run on a device

Install this build, select `DRY_RUN` in the controller, and enable both its
notification listener and accessibility service. Wait for a genuine Fomo buy
notification. Tap **Refresh events** in the controller. `FILTERED` and its
`reason=` explain a model rejection; `INTENT_UNAVAILABLE` identifies a missing
or canceled content intent; `UI_TIMEOUT` means Fomo did not show the expected
coin within eight seconds; `SCREENSHOT_FAILED` records the capture error.
`DRY_RUN_VERIFIED` includes the saved image path. A sell is selected only after
a matching dry-run buy created a paper position for that trader and coin.

For platform launch diagnostics, collect the device log soon after a genuine
selected notification:

~~~powershell
adb -s ZY22L495GB logcat -d -v time | Select-String 'FomoNotificationClear|Background activity|ActivityTaskManager|com.dwu.fomocontroller|family.fomo.app'
~~~

An `adb shell cmd notification post` notification belongs to the Android shell
package. It tests a manual tap but cannot reach this listener's Fomo package
filter, model, paper ledger, or screenshot path. Launching Fomo's activity with
`am start` likewise does not test its notification deep link. On Android 14+,
the controller opts in when sending Fomo's content intent, but the creator's
restrictions or the device's background launch policy can still prevent an
unattended launch. Inspect `UI_TIMEOUT` and logcat in that case.

### PREPARE

Requires calibrated resource IDs.

For a qualifying event it:

1. opens the exact notification;
2. verifies the expected coin;
3. opens the calibrated Buy or Sell entry form;
4. attempts to put \`sourceAmount * copyRatio\` into the calibrated amount field;
5. stops and records \`PREPARED_BUY\` or \`PREPARED_SELL\`.

It does **not** press a final review, confirm, swap, submit, or transaction control.

After manually completing the prepared action in Fomo, use **Confirm latest
prepared trade executed**. If it was not completed, use **Reject latest prepared
trade**. Until one of those actions is chosen, its capital stays reserved. This
prevents later notifications from spending the same cash or selling a position
that was never acquired.

## Running without taking over Windows

All runtime notification and UI work happens inside Android.

Once validated, the emulator itself can be started without a visible window:

~~~bat
emulator @YOUR_AVD_NAME -no-window -no-audio
~~~

The controller does not send Windows mouse or keyboard input.

## Event states

Typical successful flow:

~~~text
RECEIVED
PARSED
QUEUED
OPENING
VERIFYING
DRY_RUN_VERIFIED
~~~

or, after selector calibration:

~~~text
RECEIVED
PARSED
QUEUED
OPENING
VERIFYING
BUY_FIND_ENTRY / SELL_FIND_ENTRY
BUY_FILL_AMOUNT / SELL_FILL_AMOUNT
PREPARED_BUY / PREPARED_SELL
~~~

Fail-closed states include:

~~~text
PARSE_FAILED
FILTERED
EXPIRED
INTENT_UNAVAILABLE
INTENT_CANCELED
PAGE_MISMATCH
SELECTORS_NOT_CALIBRATED
UI_ELEMENT_MISSING
UI_ACTION_FAILED
~~~

## Build from command line

The repository includes the Gradle 9.6 wrapper, including the wrapper JAR. A
system-wide Gradle installation is not required.

From the `android-fomo-controller` directory on Windows:

~~~bat
.\gradlew.bat --version
.\gradlew.bat testDebugUnitTest
.\gradlew.bat assembleDebug
~~~

On macOS or Linux, use `./gradlew` instead.

The wrapper pins Gradle 9.6.0 and verifies the downloaded binary distribution
against Gradle's published SHA-256 checksum.

The APK will be under:

~~~text
android-fomo-controller\app\build\outputs\apk\debug\
~~~

Android Studio should also detect and use the committed wrapper automatically.

## Important limitations

- Fomo's actual accessibility hierarchy has not been observed from your emulator yet, so its resource IDs cannot be safely pre-filled.
- PREPARE therefore remains locked until you calibrate those IDs.
- The prototype does not infer whether a final on-chain/app transaction actually completed.
- PREPARE therefore requires explicit confirmation or rejection from the dashboard.
- The ledger estimates position value from the source notification's market-cap
  ratio. It is not an on-chain balance or fill-price reconciliation.
- Source data identifies tokens by ticker, not mint/contract. Same-ticker
  collisions remain a known risk and fail-safe automation still requires mint capture.
- It intentionally does not implement unattended final transaction submission.
