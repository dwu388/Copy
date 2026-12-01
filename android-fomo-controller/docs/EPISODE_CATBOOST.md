# Episode-weighted CatBoost paper forecast

This branch extends the merged integrated-paper controller. The tracked
`app/src/main/assets/episode_catboost.bin` is ready for APK packaging; no
local model training is required. The raw notification CSV and private replay
outputs are not committed. The model is **paper-only**. PREPARE and the
production champion remain on the existing forecast; CORRECTED and LEGACY
remain selectable for separate DRY_RUN sessions.

The trainer uses main's `notification_24h_net_reference_v1` labels: every buy
needs a complete 24-hour observation horizon, an early source sell resolves
at the first sell, and an unresolved buy expires at its scheduled deadline.
A fresh matching notification quote within five minutes can mark an expiry;
otherwise its zero proceeds are an **assumed loss**, not evidence of a worthless
asset. Buys in one sell or timeout lifecycle share total training weight one.
Positive reference net P&L at 1:20 and standard per-lot fees is the classifier
target. The ROI regressor clips gross returns to [-1, 3]. Features are trader,
log market cap, and log source amount; unknown traders have no one-hot flag.
Training labels were known before October 24, validation ranks and ROI
uncertainty were fixed from October 24–31, and November 1 onward was withheld
from fitting and calibration. The tracked asset SHA-256 is
`fefecb96b62b498f8adc683fe231942fc8590be5a76e21b3899c248120ab7438`.
The fitted asset contains artificial feature
combinations for Python/Kotlin parity, not raw notification records.

CATBOOST in DRY_RUN uses the bundled Adaptive Hybrid v2 policy: 1:20 starting
ratio and 1:15 / 1:10 promotions, NORMAL/CAUTION/DEFENSIVE controls, reserves,
fees, and exposure limits. It also uses main's stricter cost gate, 20% latched
loss pause, source purchase floor, 24-hour paper expiry, and existing
notification-open/screenshot path. The paper preset sets MODEL, CATBOOST,
market cap **strictly below $50,000**, source purchase **at least $1,000**,
WARN trader guard, and a 20% loss pause. WARN records trader history without
blocking entries. Sells and expiries continue when the loss pause is latched.
The market-cap and source floors remain editable for separately archived paper
sessions.

The supplied retrospective data does **not** establish that < $50k is an
optimal cutoff or that CatBoost outperforms the legacy forecast under this
preset. Higher-cap winners exist, and some extreme ticker-based returns cannot
be verified without contract identities. A future comparison needs fresh,
independent notification outcomes and real device execution evidence.

## Install and start a fresh paper session

From `C:\Users\yiumi\Desktop\Copy\android-fomo-controller` in PowerShell,
check out the PR branch or the merged main before running:

```powershell
$serial = "ZY22L495GB"
$env:JAVA_HOME = "C:\Program Files\Android\Android Studio\jbr"
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
.\gradlew.bat testDebugUnitTest assembleDebug
if ($LASTEXITCODE -ne 0) { throw "Build/tests failed; do not install an older APK." }
adb -s $serial install -r .\app\build\outputs\apk\debug\app-debug.apk
if ($LASTEXITCODE -ne 0) { throw "APK install failed." }
adb -s $serial shell dumpsys package com.dwu.fomocontroller | Select-String 'versionName|versionCode'
adb -s $serial shell am start -n com.dwu.fomocontroller/.MainActivity
```

Expected version: 0.6.0 (code 8). No `pm clear` is needed: the **Apply paper
preset + archive/start new $1,000 session** button archives the prior paper
ledger and starts a separate wallet while retaining raw notifications, trader
history, app permissions, and other audit data. Export/backup your current
session first if you need an off-device copy. Select standard fees and Save
settings to match the reference replay. Switch to OBSERVE and resolve any
prepared trades, then tap the preset button once. Confirm DRY_RUN, MODEL,
CATBOOST model `episode_catboost_24h_v1`, market cap < $50k, source >= $1k,
WARN trader history, 20% loss pause and $1,000 cash. The `CORRECTED` option
still requires its separately built private asset; CATBOOST is bundled.

The Gradle APK build and physical-device UI execution must be checked on the
Windows device. The local Kotlin/JUnit tests and model parity fixtures alone
do not establish that screenshots and notification intents work on the phone.

## Reproduce the model and replay

If retraining from a private export, use the same cutoffs and compare the
artifact SHA-256 to the shipped asset before replacing it. The raw file must
stay outside Git:

```powershell
.\.learning-venv\Scripts\python.exe -m pip install -r .\learning\requirements.txt
.\.learning-venv\Scripts\python.exe -m learning.train_episode_catboost `
  .\fomo_buy_sell_notifications.csv .\app\src\main\assets\episode_catboost.bin `
  --train-before 2026-10-24 --test-start 2026-11-01
.\.learning-venv\Scripts\python.exe -m learning.replay_episode_catboost `
  .\fomo_buy_sell_notifications.csv .\app\src\main\assets\episode_catboost.bin `
  --start 2026-11-01 --max-market-cap 50000 --min-source 1000 --strict-margin
```

The replay uses immediate notification-price fills, no UI failures, standard
fees, the full adaptive ladder and the loss pause. It is a scenario analysis,
not a live-wallet reconciliation or evidence of future profit.
