package com.dwu.fomocontroller

import android.app.Activity
import android.content.Intent
import android.graphics.Typeface
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import com.dwu.fomocontroller.automation.AutomationCoordinator
import com.dwu.fomocontroller.automation.FomoSelectors
import com.dwu.fomocontroller.config.AppPreferences
import com.dwu.fomocontroller.data.EventDatabase
import com.dwu.fomocontroller.model.ControllerMode
import com.dwu.fomocontroller.strategy.AdaptiveHybridEngine
import com.dwu.fomocontroller.strategy.TraderGuardMode
import com.dwu.fomocontroller.strategy.EntryStyle
import com.dwu.fomocontroller.strategy.PaperForecast
import java.io.File
import java.text.DateFormat
import java.util.Date

class MainActivity : Activity() {
    private lateinit var prefs: AppPreferences
    private lateinit var db: EventDatabase

    private lateinit var modeSpinner: Spinner
    private lateinit var feeSpinner: Spinner
    private lateinit var traderGuardSpinner: Spinner
    private lateinit var traderRateInput: EditText
    private lateinit var entryStyleSpinner: Spinner
    private lateinit var paperForecastSpinner: Spinner
    private lateinit var entryCapInput: EditText
    private lateinit var entrySourceInput: EditText
    private lateinit var lossLimitInput: EditText
    private lateinit var maxAgeInput: EditText
    private lateinit var statusView: TextView
    private lateinit var recorderView: TextView
    private lateinit var eventsView: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        prefs = AppPreferences(applicationContext)
        db = EventDatabase(applicationContext)
        AutomationCoordinator.initialize(applicationContext)
        AdaptiveHybridEngine.initialize(applicationContext)

        setContentView(buildUi())
        loadSettingsIntoUi()
        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun buildUi(): View {
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(32, 32, 32, 48)
        }

        root.addView(TextView(this).apply {
            text = "Fomo Controller"
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
        })

        root.addView(TextView(this).apply {
            text = "All runtime notification/UI control stays inside Android. Start with OBSERVE, then DRY_RUN."
            textSize = 15f
            setPadding(0, 8, 0, 18)
        })

        root.addView(label("Mode"))
        modeSpinner = Spinner(this)
        val modes = ControllerMode.entries.map { it.name }
        modeSpinner.adapter = ArrayAdapter(
            this,
            android.R.layout.simple_spinner_dropdown_item,
            modes
        )
        modeSpinner.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                prefs.mode = ControllerMode.entries[position]
                refreshStatus()
            }
            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        root.addView(modeSpinner)

        root.addView(label("Adaptive Hybrid v2 risk ladder fees"))
        feeSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(
                this@MainActivity,
                android.R.layout.simple_spinner_dropdown_item,
                listOf("Standard: max(\$0.95, 0.50%)", "10% code: max(\$0.855, 0.45%)")
            )
        }
        root.addView(feeSpinner)

        root.addView(label("Entry selection"))
        entryStyleSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("MODEL — forecast + risk controls", "RULE_ONLY — paper only, hard fee ceiling"))
        }
        root.addView(entryStyleSpinner)
        root.addView(label("DRY_RUN forecast"))
        paperForecastSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("CATBOOST — episode-weighted paper forecast", "CORRECTED — calibrated 24h paper experiment", "LEGACY — bundled/active champion comparison"))
        }
        root.addView(paperForecastSpinner)
        entryCapInput = numberInput()
        entrySourceInput = numberInput()
        lossLimitInput = numberInput()
        root.addView(label("Entry market cap must be below (USD)")); root.addView(entryCapInput)
        root.addView(label("Minimum source purchase (USD)")); root.addView(entrySourceInput)
        root.addView(label("Pause new entries at drawdown (%)")); root.addView(lossLimitInput)
        root.addView(TextView(this).apply {
            text = "Loss pause is latched until acknowledged. Fresh notification marks can reveal losses before a sell; " +
                "unpriced positions remain at cost and are shown separately. These are not live executable prices. Sells remain enabled."
            textSize = 13f
        })
        root.addView(Button(this).apply {
            text = "Apply paper preset + archive/start new $1,000 session"
            setOnClickListener {
                runCatching {
                    require(prefs.mode != ControllerMode.PREPARE) { "Switch to OBSERVE and resolve prepared trades first." }
                    prefs.mode = ControllerMode.OBSERVE
                    AutomationCoordinator.pauseAndClearQueue()
                    prefs.entryStyle = EntryStyle.MODEL
                    prefs.paperForecast = PaperForecast.CATBOOST
                    prefs.entryMaxCap = 50000.0
                    prefs.entryMinSource = 1000.0
                    prefs.lossPauseFraction = .20
                    prefs.traderGuardMode = TraderGuardMode.WARN
                    prefs.traderMinimumWinRate = .50
                    AdaptiveHybridEngine.startNewPaperSession()
                    prefs.mode = ControllerMode.DRY_RUN
                }.onSuccess {
                    Toast.makeText(this@MainActivity, "New experimental paper session started; prior ledger archived.", Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    Toast.makeText(this@MainActivity, "Paper session not started: ${error.message}", Toast.LENGTH_LONG).show()
                }
                loadSettingsIntoUi(); refresh()
            }
        })
        root.addView(Button(this).apply {
            text = "Archive/start $1,000 paper session using saved settings"
            setOnClickListener {
                runCatching {
                    require(prefs.mode != ControllerMode.PREPARE) { "Switch to OBSERVE and resolve prepared trades first." }
                    prefs.mode = ControllerMode.OBSERVE
                    AutomationCoordinator.pauseAndClearQueue()
                    AdaptiveHybridEngine.startNewPaperSession()
                    prefs.mode = ControllerMode.DRY_RUN
                }.onSuccess {
                    Toast.makeText(this@MainActivity, "Paper session started with saved strategy settings.", Toast.LENGTH_LONG).show()
                }.onFailure { error ->
                    Toast.makeText(this@MainActivity, "Paper session not started: ${error.message}", Toast.LENGTH_LONG).show()
                }
                loadSettingsIntoUi(); refresh()
            }
        })
        root.addView(Button(this).apply {
            text = "Resume paper entries / acknowledge a new loss anchor"
            setOnClickListener {
                runCatching { AdaptiveHybridEngine.resumePaperEntries() }
                    .onFailure { error -> Toast.makeText(this@MainActivity, error.message, Toast.LENGTH_LONG).show() }
                refresh()
            }
        })

        root.addView(label("Trader win-rate guard"))
        traderGuardSpinner = Spinner(this).apply {
            adapter = ArrayAdapter(this@MainActivity, android.R.layout.simple_spinner_dropdown_item,
                listOf("OFF", "WARN — keep existing buy decisions", "FILTER — skip low/unknown histories"))
        }
        root.addView(traderGuardSpinner)
        traderRateInput = numberInput()
        root.addView(label("Minimum recent net win rate (%)"))
        root.addView(traderRateInput)
        root.addView(TextView(this).apply {
            text = "Last 20 completed source-trade episodes, including skipped buys and 24h timeout assumptions. " +
                "Standard fees at a reference 1:20 size. History starts with this update; " +
                "FILTER skips traders until 20 episodes are known. Sells are never blocked."
            textSize = 13f
        })

        maxAgeInput = numberInput()
        root.addView(label("Maximum event age (seconds)"))
        root.addView(maxAgeInput)

        root.addView(Button(this).apply {
            text = "Save settings"
            setOnClickListener { saveSettings() }
        })

        root.addView(Button(this).apply {
            text = "Notification access"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        })

        root.addView(Button(this).apply {
            text = "Accessibility settings"
            setOnClickListener {
                startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        })

        root.addView(Button(this).apply {
            text = "Pause / clear automation queue"
            setOnClickListener {
                AutomationCoordinator.pauseAndClearQueue()
                refreshStatus()
            }
        })

        root.addView(Button(this).apply {
            text = "Confirm latest prepared trade executed"
            setOnClickListener {
                Toast.makeText(
                    this@MainActivity,
                    AdaptiveHybridEngine.confirmLatestPrepared(),
                    Toast.LENGTH_LONG
                ).show()
                refresh()
            }
        })

        root.addView(Button(this).apply {
            text = "Reject latest prepared trade"
            setOnClickListener {
                Toast.makeText(
                    this@MainActivity,
                    AdaptiveHybridEngine.rejectLatestPrepared(),
                    Toast.LENGTH_LONG
                ).show()
                refresh()
            }
        })

        statusView = TextView(this).apply {
            textSize = 15f
            setPadding(0, 20, 0, 12)
        }
        root.addView(statusView)

        recorderView = TextView(this).apply {
            textSize = 15f
            setPadding(0, 8, 0, 12)
        }
        root.addView(recorderView)

        root.addView(Button(this).apply {
            text = "Export raw buy/sell CSV"
            setOnClickListener { exportRawRecorder() }
        })

        root.addView(Button(this).apply {
            text = "Export recursive-learning CSV"
            setOnClickListener { exportLearningData() }
        })

        root.addView(Button(this).apply {
            text = "Export execution-calibration CSV"
            setOnClickListener { exportExecutionData() }
        })

        root.addView(Button(this).apply {
            text = "Export trader and paper-safety audit"
            setOnClickListener {
                val directory = getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
                    ?: File(filesDir, "exports")
                Thread {
                    runCatching { AdaptiveHybridEngine.exportTraderGuard(directory) }
                        .onSuccess { (checks, episodes) -> runOnUiThread {
                            Toast.makeText(this@MainActivity,
                                "Exported $checks trader checks and $episodes outcomes to $directory",
                                Toast.LENGTH_LONG).show()
                        } }
                        .onFailure { error -> runOnUiThread {
                            Toast.makeText(this@MainActivity, "Trader export failed: ${error.message}",
                                Toast.LENGTH_LONG).show()
                        } }
                }.start()
            }
        })

        root.addView(Button(this).apply {
            text = "Reset trader history (FILTER waits for 20 new episodes)"
            setOnClickListener {
                runCatching { AdaptiveHybridEngine.resetTraderHistory() }
                    .onSuccess { refreshStatus() }
                    .onFailure { error -> Toast.makeText(this@MainActivity,
                        "Trader reset failed: ${error.message}", Toast.LENGTH_LONG).show() }
            }
        })

        root.addView(Button(this).apply {
            text = "Refresh events"
            setOnClickListener { refresh() }
        })

        root.addView(Button(this).apply {
            text = "Clear controller state log"
            setOnClickListener {
                db.clear()
                refresh()
            }
        })

        root.addView(TextView(this).apply {
            text = "Recent events"
            textSize = 20f
            setTypeface(typeface, Typeface.BOLD)
            setPadding(0, 24, 0, 8)
        })

        eventsView = TextView(this).apply {
            textSize = 13f
            setTextIsSelectable(true)
            typeface = Typeface.MONOSPACE
        }
        root.addView(eventsView)

        return ScrollView(this).apply {
            addView(root)
        }
    }

    private fun label(textValue: String) = TextView(this).apply {
        text = textValue
        textSize = 14f
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, 14, 0, 2)
    }

    private fun numberInput() = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
    }

    private fun loadSettingsIntoUi() {
        modeSpinner.setSelection(ControllerMode.entries.indexOf(prefs.mode))
        feeSpinner.setSelection(if (prefs.feeDiscount == 0.10) 1 else 0)
        traderGuardSpinner.setSelection(TraderGuardMode.entries.indexOf(prefs.traderGuardMode))
        traderRateInput.setText((prefs.traderMinimumWinRate * 100).toString())
        entryStyleSpinner.setSelection(EntryStyle.entries.indexOf(prefs.entryStyle))
        paperForecastSpinner.setSelection(PaperForecast.entries.indexOf(prefs.paperForecast))
        entryCapInput.setText(prefs.entryMaxCap.toString())
        entrySourceInput.setText(prefs.entryMinSource.toString())
        lossLimitInput.setText((prefs.lossPauseFraction * 100).toString())
        maxAgeInput.setText(prefs.maxEventAgeSeconds.toString())
    }

    private fun saveSettings() {
        val maxAge = maxAgeInput.text.toString().toLongOrNull()
        val traderRate = traderRateInput.text.toString().toDoubleOrNull()
        val cap = entryCapInput.text.toString().toDoubleOrNull()
        val source = entrySourceInput.text.toString().toDoubleOrNull()
        val loss = lossLimitInput.text.toString().toDoubleOrNull()

        if (maxAge == null || maxAge <= 0L) {
            Toast.makeText(this, "Enter a positive maximum event age.", Toast.LENGTH_LONG).show()
            return
        }

        if (traderRate == null || !traderRate.isFinite() || traderRate !in 0.0..100.0) {
            Toast.makeText(this, "Enter a trader win rate from 0 to 100%.", Toast.LENGTH_LONG).show()
            return
        }
        if (cap == null || !cap.isFinite() || cap <= 0 || source == null || !source.isFinite() || source < 0 ||
            loss == null || !loss.isFinite() || loss <= 0 || loss >= 100) {
            Toast.makeText(this, "Enter a positive cap, nonnegative source minimum, and loss limit between 0 and 100%.", Toast.LENGTH_LONG).show()
            return
        }

        prefs.feeDiscount = if (feeSpinner.selectedItemPosition == 1) 0.10 else 0.0
        prefs.maxEventAgeSeconds = maxAge
        prefs.traderGuardMode = TraderGuardMode.entries[traderGuardSpinner.selectedItemPosition]
        prefs.traderMinimumWinRate = traderRate / 100.0
        prefs.entryStyle = EntryStyle.entries[entryStyleSpinner.selectedItemPosition]
        prefs.paperForecast = PaperForecast.entries[paperForecastSpinner.selectedItemPosition]
        prefs.entryMaxCap = cap
        prefs.entryMinSource = source
        prefs.lossPauseFraction = loss / 100.0
        Toast.makeText(this, "Settings saved.", Toast.LENGTH_SHORT).show()
        refreshStatus()
    }

    private fun refresh() {
        refreshStatus()
        refreshRecorderStatus()

        val format = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
        val rows = db.recent(40)
        eventsView.text = if (rows.isEmpty()) {
            "No events captured yet."
        } else {
            rows.joinToString("\n\n") { event ->
                buildString {
                    append(format.format(Date(event.capturedTime)))
                    append("  ")
                    append(event.state)
                    append("\n")
                    append(event.action ?: "-")
                    append("  ")
                    append(event.trader ?: "-")
                    append("  ")
                    append(event.coin ?: "-")
                    append("\nMC=")
                    append(event.marketCap ?: "-")
                    append(" source=")
                    append(event.sourceAmount ?: "-")
                    append(" copy=")
                    append(event.copyAmount ?: "-")
                    append("\n")
                    append(event.title)
                    append("\n")
                    append(event.rawText)
                    if (!event.failureReason.isNullOrBlank()) {
                        append("\nreason=")
                        append(event.failureReason)
                    }
                }
            }
        }
    }

    private fun refreshRecorderStatus() {
        val stats = db.recorderStats()
        val latest = stats.latestPostTime?.let {
            DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM)
                .format(Date(it))
        } ?: "none yet"
        recorderView.text = buildString {
            append("Raw recorder: ")
            append(stats.total)
            append(" rows")
            append("\nBuys: ")
            append(stats.buys)
            append("   Sells: ")
            append(stats.sells)
            append("\nLatest post: ")
            append(latest)
            append("\nDatabase: ")
            append(getDatabasePath(EventDatabase.DB_NAME).absolutePath)
        }
    }

    private fun exportRawRecorder() {
        val directory = getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
            ?: File(filesDir, "exports")
        val destination = File(directory, "fomo_buy_sell_notifications.csv")
        Thread {
            runCatching { db.exportRecordedCsv(destination) }
                .onSuccess { rows ->
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            "Exported $rows raw rows to ${destination.absolutePath}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                .onFailure { error ->
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            "Raw export failed: ${error.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
        }.start()
    }

    private fun exportLearningData() {
        val directory = getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
            ?: File(filesDir, "exports")
        val destination = File(directory, "copy_learning_opportunities.csv")
        Thread {
            runCatching { AdaptiveHybridEngine.exportLearningCsv(destination) }
                .onSuccess { rows ->
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            "Exported $rows learning rows to ${destination.absolutePath}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
                .onFailure { error ->
                    runOnUiThread {
                        Toast.makeText(
                            this,
                            "Learning export failed: ${error.message}",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
        }.start()
    }

    private fun exportExecutionData() {
        val directory = getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)
            ?: File(filesDir, "exports")
        val destination = File(directory, "copy_execution_events.csv")
        Thread {
            runCatching { AdaptiveHybridEngine.exportExecutionCsv(destination) }
                .onSuccess { rows ->
                    runOnUiThread {
                        Toast.makeText(this, "Exported $rows execution events.", Toast.LENGTH_LONG).show()
                    }
                }
                .onFailure { error ->
                    runOnUiThread {
                        Toast.makeText(this, "Execution export failed: ${error.message}", Toast.LENGTH_LONG).show()
                    }
                }
        }.start()
    }

    private fun refreshStatus() {
        val strategy = AdaptiveHybridEngine.status()
        statusView.text = buildString {
            append("Controller: ")
            append(AutomationCoordinator.status())
            append("\nMode: ")
            append(prefs.mode.name)
            append("\nModel: ")
            append(AdaptiveHybridEngine.modelDescription())
            append("\nTrader guard: ")
            append(AdaptiveHybridEngine.traderGuardDescription())
            append("\nEntry safety: ")
            append(AdaptiveHybridEngine.entrySafetyDescription())
            append("\nStrategy: mode=")
            append(strategy.mode)
            append(" stage=")
            append(strategy.stageRatio)
            append(" equity=$")
            append("%.2f".format(java.util.Locale.US, strategy.equity))
            append(" cash=$")
            append("%.2f".format(java.util.Locale.US, strategy.cash))
            append(" open=$")
            append("%.2f".format(java.util.Locale.US, strategy.openCost))
            append("\nPositions: ")
            append(strategy.openPositions)
            append("   Pending plans: ")
            append(strategy.pendingPlans)
            if (strategy.latestPreparedKey != null) {
                append("\nA prepared trade awaits confirmation or rejection.")
            }
            append("\nSelectors calibrated: ")
            append(FomoSelectors.calibrated)
            if (!FomoSelectors.calibrated) {
                append("\nPREPARE is fail-closed until Fomo resource IDs are calibrated.")
            }
        }
    }
}
