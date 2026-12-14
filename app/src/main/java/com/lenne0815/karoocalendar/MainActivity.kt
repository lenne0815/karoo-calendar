package com.lenne0815.karoocalendar

import android.os.Bundle
import android.view.View
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ArrayAdapter
import android.widget.Spinner
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.lenne0815.karoocalendar.calendar.AgendaSnapshot
import com.lenne0815.karoocalendar.calendar.CalendarDisplay
import com.lenne0815.karoocalendar.calendar.CalendarRepository
import com.lenne0815.karoocalendar.setup.LocalNetwork
import com.lenne0815.karoocalendar.setup.QrCodeBitmap
import com.lenne0815.karoocalendar.setup.SetupWebServer
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

class MainActivity : AppCompatActivity() {
    private lateinit var repository: CalendarRepository
    private lateinit var urlInput: EditText
    private lateinit var calendarSelector: Spinner
    private lateinit var removeCalendarButton: ImageButton
    private lateinit var configuredView: TextView
    private lateinit var statusView: TextView
    private lateinit var nowView: TextView
    private lateinit var saveButton: TextView
    private lateinit var refreshButton: TextView
    private lateinit var setupQrImage: ImageView
    private lateinit var setupStatusView: TextView
    private lateinit var setupUrlView: TextView
    private lateinit var setupActionButton: TextView
    private lateinit var eventsLayout: LinearLayout
    private var refreshJob: Job? = null
    private var setupWebServer: SetupWebServer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        repository = CalendarRepository(this)

        urlInput = findViewById(R.id.inputCalendarUrl)
        calendarSelector = findViewById(R.id.spinnerCalendar)
        removeCalendarButton = findViewById(R.id.btnRemoveCalendar)
        calendarSelector.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item,
            listOf("Calendar 1", "Calendar 2"))
        configuredView = findViewById(R.id.txtConfigured)
        statusView = findViewById(R.id.txtStatus)
        nowView = findViewById(R.id.txtNow)
        saveButton = findViewById(R.id.btnSave)
        refreshButton = findViewById(R.id.btnRefresh)
        setupQrImage = findViewById(R.id.imgSetupQr)
        setupStatusView = findViewById(R.id.txtSetupStatus)
        setupUrlView = findViewById(R.id.txtSetupUrl)
        setupActionButton = findViewById(R.id.btnSetupAction)
        eventsLayout = findViewById(R.id.layoutEvents)

        saveButton.setOnClickListener { saveUrlFromInput() }
        removeCalendarButton.setOnClickListener {
            repository.clearCalendarUrl(calendarSelector.selectedItemPosition + 1)
            urlInput.text?.clear()
            render(repository.snapshot())
            refreshCalendar(replaceRunning = true)
        }
        refreshButton.setOnClickListener { refreshCalendar() }
        setupActionButton.setOnClickListener {
            if (setupWebServer == null) {
                startSetupServer()
            } else {
                stopSetupServer("Setup stopped")
            }
        }

        if (seedDebugUrlIfPresent()) refreshCalendar()
        updateSetupServerUi()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                while (isActive) {
                    render(repository.snapshot())
                    if (repository.shouldRefresh()) refreshCalendar(force = false)
                    delay(60_000L - System.currentTimeMillis() % 60_000L)
                }
            }
        }
    }

    override fun onNewIntent(intent: android.content.Intent?) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (seedDebugUrlIfPresent()) {
            refreshCalendar(replaceRunning = true)
        }
    }

    override fun onResume() {
        super.onResume()
        if (setupWebServer != null) {
            updateSetupServerUi()
        }
    }

    override fun onStop() {
        stopSetupServer("Setup stopped")
        super.onStop()
    }

    override fun onDestroy() {
        stopSetupServer("Setup stopped")
        super.onDestroy()
    }

    private fun seedDebugUrlIfPresent(): Boolean {
        if (!BuildConfig.DEBUG) return false
        val value = intent?.getStringExtra(EXTRA_DEBUG_ICS_URL)?.trim().orEmpty()
        if (value.isBlank()) return false
        return runCatching {
            repository.saveCalendarUrl(value)
            intent?.removeExtra(EXTRA_DEBUG_ICS_URL)
            urlInput.text?.clear()
            true
        }.getOrElse {
            statusView.text = it.message ?: "Unable to save debug URL"
            false
        }
    }

    private fun startSetupServer() {
        if (setupWebServer != null) return
        val server = SetupWebServer(
            saveCalendars = { repository.saveCalendars(it) },
            calendarStatus = { repository.snapshot().calendars },
            onSaved = {
                runOnUiThread {
                    render(repository.snapshot())
                    stopSetupServer("Saved from phone")
                    refreshCalendar(replaceRunning = true)
                }
            },
        )
        setupWebServer = server
        runCatching {
            server.start()
            updateSetupServerUi()
        }.onFailure {
            server.stop()
            setupWebServer = null
            setupQrImage.visibility = View.GONE
            setupUrlView.text = ""
            setupStatusView.text = it.message ?: "Setup server unavailable"
            setupActionButton.text = getString(R.string.start_setup)
        }
    }

    private fun stopSetupServer(message: String) {
        setupWebServer?.stop()
        setupWebServer = null
        setupQrImage.visibility = View.GONE
        setupUrlView.visibility = View.GONE
        setupUrlView.text = ""
        setupStatusView.text = message
        setupActionButton.text = getString(R.string.start_setup)
    }

    private fun updateSetupServerUi(message: String? = null) {
        val server = setupWebServer
        val port = server?.port
        if (server == null || port == null) {
            setupQrImage.visibility = View.GONE
            setupUrlView.visibility = View.GONE
            setupUrlView.text = ""
            setupStatusView.text = message ?: "Setup stopped"
            setupActionButton.text = getString(R.string.start_setup)
            return
        }

        val ipAddress = LocalNetwork.bestIpv4Address(this)
        if (ipAddress.isNullOrBlank()) {
            setupQrImage.visibility = View.GONE
            setupUrlView.visibility = View.GONE
            setupUrlView.text = ""
            setupStatusView.text = message ?: "No local network address"
            setupActionButton.text = getString(R.string.stop_setup)
            return
        }

        val setupUrl = "http://$ipAddress:$port${server.path}"
        val qrSize = dp(120)
        setupQrImage.setImageBitmap(QrCodeBitmap.encode(setupUrl, qrSize))
        setupQrImage.visibility = View.VISIBLE
        setupUrlView.visibility = View.VISIBLE
        setupUrlView.text = setupUrl
        setupStatusView.text = message ?: "Scan from the same Wi-Fi"
        setupActionButton.text = getString(R.string.stop_setup)
    }

    private fun saveUrlFromInput() {
        val value = urlInput.text?.toString()?.trim().orEmpty()
        if (value.isBlank()) {
            statusView.setText(R.string.missing_url)
            return
        }
        runCatching {
            repository.saveCalendarUrl(value, calendarSelector.selectedItemPosition + 1)
            urlInput.text?.clear()
            hideKeyboard()
            render(repository.snapshot())
            refreshCalendar(replaceRunning = true)
        }.onFailure {
            statusView.text = it.message ?: "Unable to save URL"
        }
    }

    private fun refreshCalendar(replaceRunning: Boolean = false, force: Boolean = true) {
        val previous = refreshJob
        if (previous?.isActive == true && !replaceRunning) return
        previous?.cancel()
        refreshJob = lifecycleScope.launch {
            previous?.join()
            setRefreshing(true)
            statusView.setText(R.string.refreshing)
            try {
                repository.refreshToday(force)
            } finally {
                setRefreshing(false)
                render(repository.snapshot())
            }
        }
    }

    private fun setRefreshing(refreshing: Boolean) {
        refreshButton.isEnabled = !refreshing
        refreshButton.alpha = if (refreshing) 0.55f else 1f
    }

    private fun render(snapshot: AgendaSnapshot) {
        val zone = ZoneId.systemDefault()
        val now = Instant.now()
        configuredView.text = if (snapshot.configured) {
            snapshot.calendars.joinToString(" + ") { it.name }
        } else {
            "No private iCal URL saved"
        }
        if (refreshButton.isEnabled) statusView.text = CalendarDisplay.statusLabel(snapshot, now, zone)
        nowView.text = getString(R.string.today, LocalDate.parse(snapshot.dayIso)
            .format(DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())))
        renderEvents(snapshot, zone, now)
    }

    private fun renderEvents(snapshot: AgendaSnapshot, zone: ZoneId, now: Instant) {
        eventsLayout.removeAllViews()
        if (!snapshot.configured) return
        if (snapshot.events.isEmpty()) {
            val title = if (snapshot.missingDay) R.string.agenda_incomplete else R.string.no_events
            eventsLayout.addView(eventView(getString(title), "", false))
            return
        }
        snapshot.events.forEach { event ->
            val active = CalendarDisplay.isNowEvent(event, now)
            eventsLayout.addView(
                eventView(
                    title = event.title,
                    subtitle = listOf(CalendarDisplay.eventTimeLabel(event, zone),
                        CalendarDisplay.eventSourceLabel(event)).filter { it.isNotBlank() }.joinToString(" | "),
                    active = active,
                ),
            )
        }
    }

    private fun eventView(title: String, subtitle: String, active: Boolean): View {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = ContextCompat.getDrawable(this@MainActivity, R.drawable.bg_panel)
            setPadding(dp(8), dp(7), dp(8), dp(7))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(6)
            }
        }
        val timeView = TextView(this).apply {
            text = subtitle
            setTextColor(ContextCompat.getColor(this@MainActivity, if (active) R.color.karoo_green else R.color.karoo_text_dim))
            textSize = 12f
            maxLines = 1
        }
        val titleView = TextView(this).apply {
            text = title
            setTextColor(ContextCompat.getColor(this@MainActivity, R.color.white))
            textSize = 18f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            maxLines = 2
        }
        if (subtitle.isNotEmpty()) container.addView(timeView)
        container.addView(titleView)
        return container
    }

    private fun hideKeyboard() {
        val imm = getSystemService(InputMethodManager::class.java)
        imm?.hideSoftInputFromWindow(urlInput.windowToken, 0)
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_DEBUG_ICS_URL = "com.lenne0815.karoocalendar.DEBUG_ICS_URL"
    }
}
