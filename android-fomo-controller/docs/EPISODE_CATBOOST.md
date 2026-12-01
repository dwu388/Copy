# Locally trained episode-weighted CatBoost paper forecast

This PR adds a portable CatBoost evaluator and a trainer. The notification CSV,
trained forecast, and derived evaluation metrics stay private. Public source
builds fall back to the existing Adaptive Hybrid v2 forecast. To test the new
forecast, train from the private raw export and build an APK on your computer;
the ignored asset is packaged into that APK only.

A source sell closes earlier buys for a trader/ticker as one training episode.
Unclosed buys mature after 24 hours; only a fresh five-minute notification
quote can value a timeout, otherwise it is an assumed full loss. Each buy in
an episode receives weight `1 / episode_lot_count`. The classifier label is
positive reference net P&L at 1:20 with standard per-lot fees. The ROI
regressor uses clipped gross market-cap return in [-1, 3]. The trainer
requires chronological train, calibration, and test windows. It calibrates
confidence ranks and conservative ROI error on validation, never on test.

The CatBoost forecast uses the unchanged Adaptive Hybrid v2 policy: reserve,
fees, modes, exposure limits, and the 1:20 to 1:15 to 1:10 risk ladder. Buys
at market cap **$50,000 or higher** are skipped. Trader history still observes
all valid source buys. The default WARN mode records poor or unknown trader
history without blocking entries. Sells and 24-hour paper expiries continue.

## Train and review privately

From `android-fomo-controller` in PowerShell, with the raw CSV present locally:

```powershell
py -m venv .learning-venv
.\.learning-venv\Scripts\python.exe -m pip install -r .\learning\requirements.txt
.\.learning-venv\Scripts\python.exe -m learning.train_episode_catboost `
  .\fomo_buy_sell_notifications.csv `
  .\app\src\main\assets\episode_catboost.bin `
  --train-before YYYY-MM-DD --test-start YYYY-MM-DD
.\.learning-venv\Scripts\python.exe -m learning.replay_episode_catboost `
  .\fomo_buy_sell_notifications.csv `
  .\app\src\main\assets\episode_catboost.bin `
  --start YYYY-MM-DD --max-market-cap 50000
```

`episode_catboost.bin` is ignored by git. The training command prints private
validation/test metrics and the input and artifact hashes to the local console;
the replay prints the legacy and CatBoost wallet comparisons. Inspect those
before deciding whether to run the paper trial. Source and APK build files
must not be committed to the public repository.

## Install on the test device and reset the paper account

In `C:\Users\yiumi\Desktop\Copy\android-fomo-controller`, after checking out
the PR branch and generating the ignored asset above:

```powershell
.\gradlew.bat testDebugUnitTest assembleDebug
adb -s ZY22L495GB install -r .\app\build\outputs\apk\debug\app-debug.apk
adb -s ZY22L495GB shell am force-stop com.dwu.fomocontroller
adb -s ZY22L495GB shell pm clear com.dwu.fomocontroller
adb -s ZY22L495GB shell monkey -p com.dwu.fomocontroller 1
adb -s ZY22L495GB shell dumpsys package com.dwu.fomocontroller | Select-String 'versionCode|versionName'
```

`pm clear` resets the $1,000 paper wallet, raw notification log, guard history,
settings, and previously promoted champions. Export or back up records you
want to keep before clearing app data; Fomo's app data is not cleared.
Re-enable notification-listener and accessibility permissions in Android
settings. Select DRY_RUN, set guard WARN and standard fees, and Save settings.
Check the dashboard shows model `episode_catboost_local_v1`, source `bundled`,
and $1,000 paper cash. If it shows `adaptive_hybrid_v2`, the ignored local asset
was missing from the APK; rebuild after training. An APK and physical-device
run have not been validated in the development environment.

Notification prices are proxies for fills, and ticker-only matching, missing
notifications, source partial sells, UI latency, and timeout marks can change
observed outcomes materially. A historical replay cannot establish future
profitability.
