package com.davidlang.wifimapper

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import java.util.concurrent.Executors

/** DGPS/NTRIP. Back returns to Settings. Search uses the phone's GPS fix. */
class DgpsActivity : Activity() {
    private val io = AppClock.singleThread()
    private var location: LocationManager? = null
    private var listener: LocationListener? = null
    private var lastFix: Location? = null
    private var searching = false
    private var accountKey = ""
    private lateinit var status: TextView
    private lateinit var accounts: LinearLayout
    private lateinit var note: TextView
    private lateinit var emailField: EditText
    private lateinit var intervalField: EditText
    private lateinit var shortestField: EditText
    private data class AccountFieldGroup(val host: String, val user: EditText, val pass: EditText, val lat: Double, val lon: Double)
    private val accountFields = ArrayList<AccountFieldGroup>()

    private fun editBox(hintText: String, inputType: Int): EditText {
        val edit = EditText(this)
        edit.hint = hintText
        edit.inputType = inputType
        edit.setSingleLine(true)
        edit.setTextColor(UiColors.TEXT_PRIMARY)
        edit.setHintTextColor(UiColors.TEXT_MUTED)
        val padH = (12 * resources.displayMetrics.density).toInt()
        val padV = (10 * resources.displayMetrics.density).toInt()
        edit.setPadding(padH, padV, padH, padV)
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        val margin = (4 * resources.displayMetrics.density).toInt()
        lp.setMargins(0, margin, 0, margin)
        edit.layoutParams = lp
        val border = GradientDrawable()
        border.setColor(0xFFFFFFFF.toInt())
        val stroke = (1 * resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val radius = 10 * resources.displayMetrics.density
        border.setStroke(stroke, UiColors.BORDER)
        border.cornerRadius = radius
        edit.background = border
        return edit
    }

    private fun commitEmail(raw: String, triggerSearch: Boolean) {
        val before = WalkSettings.ntripEmail(this)
        val next = raw.trim()
        WalkSettings.setNtripEmail(this, raw)
        if (next != before.trim() && WalkSettings.ntrip(this).mount.isBlank()) {
            WalkSettings.clearNtripSearchPlace(this)
        }
        if (triggerSearch) {
            val fix = lastFix
            if (fix != null) considerSearch(fix.latitude, fix.longitude)
        }
    }

    private fun commitAccounts(triggerSearch: Boolean = false) {
        for (group in accountFields) {
            WalkSettings.setAccountLogin(
                this,
                group.host,
                group.user.text?.toString().orEmpty(),
                group.pass.text?.toString().orEmpty(),
            )
            if (WalkSettings.ntrip(this).mount.isBlank()) WalkSettings.clearNtripSearchPlace(this)
            if (triggerSearch) considerSearch(group.lat, group.lon)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySystemBarInsets()
        title = S("DGPS/NTRIP")
        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(pad, pad, pad, pad)
        val scroll = android.widget.ScrollView(this)
        scroll.setBackgroundColor(UiColors.BACKGROUND)
        scroll.addView(root)
        setContentView(scroll)
        root.addView(button(S("Back")) { finish() })
        status = text("")
        root.addView(status)
        root.addView(caption(S("Email for RTK2go")))
        root.addView(caption(S("RTK2go uses this email as the username and none as the password.")))
        val email = editBox(S("Email for RTK2go"), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_EMAIL_ADDRESS)
        emailField = email
        email.setText(WalkSettings.ntripEmail(this))
        email.imeOptions = EditorInfo.IME_ACTION_DONE
        email.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun afterTextChanged(s: Editable?) {
                commitEmail(s?.toString().orEmpty(), triggerSearch = false)
            }
        })
        email.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) commitEmail(email.text?.toString().orEmpty(), triggerSearch = true)
        }
        email.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                commitEmail(email.text?.toString().orEmpty(), triggerSearch = true)
                true
            } else false
        }
        root.addView(email)
        root.addView(button(S("Load caster file")) { pickCasterFile() })
        note = text("")
        root.addView(note)
        val cfg = WalkSettings.ntrip(this)
        root.addView(caption(S("How often a correction set is downloaded")))
        val interval = secondsField(cfg.intervalMs)
        intervalField = interval
        root.addView(interval)
        root.addView(caption(S("Shortest time between downloads of a correction set")))
        val shortest = secondsField(cfg.minIntervalMs)
        shortestField = shortest
        root.addView(shortest)
        interval.imeOptions = EditorInfo.IME_ACTION_DONE
        shortest.imeOptions = EditorInfo.IME_ACTION_DONE
        interval.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveSeconds(interval, shortest, intervalField = true)
        }
        interval.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveSeconds(interval, shortest, intervalField = true)
                true
            } else false
        }
        shortest.setOnFocusChangeListener { _, hasFocus ->
            if (!hasFocus) saveSeconds(interval, shortest, intervalField = false)
        }
        shortest.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_DONE) {
                saveSeconds(interval, shortest, intervalField = false)
                true
            } else false
        }
        accounts = LinearLayout(this)
        accounts.orientation = LinearLayout.VERTICAL
        root.addView(accounts)
        root.addView(caption(dgpsAccuracyText()))
        paintStatus()
    }

    override fun onStart() {
        super.onStart()
        if (QaBridge.qa) {
            paintStatus()
            return
        }
        val lm = getSystemService(LocationManager::class.java)
        location = lm
        if (lm == null || !granted(this, Manifest.permission.ACCESS_FINE_LOCATION)) {
            paintStatus()
            return
        }
        val known = try {
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
        } catch (_: Throwable) {
            null
        }
        if (known != null) onFix(known)
        val updates = object : LocationListener {
            override fun onLocationChanged(location: Location) = onFix(location)
            @Deprecated("legacy")
            override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) = Unit
            override fun onProviderEnabled(provider: String) = paintStatus()
            override fun onProviderDisabled(provider: String) = paintStatus()
        }
        listener = updates
        try {
            lm.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1000L, 0f, updates)
        } catch (_: SecurityException) {
            paintStatus()
        }
    }

    override fun onStop() {
        val lm = location
        val updates = listener
        if (lm != null && updates != null) {
            try {
                lm.removeUpdates(updates)
            } catch (_: Throwable) {
            }
        }
        listener = null
        super.onStop()
    }

    override fun onPause() {
        if (::emailField.isInitialized) {
            commitEmail(emailField.text?.toString().orEmpty(), triggerSearch = false)
        }
        if (::intervalField.isInitialized && ::shortestField.isInitialized) {
            saveSeconds(intervalField, shortestField, intervalField = false)
        }
        commitAccounts(triggerSearch = false)
        super.onPause()
    }

    override fun onDestroy() {
        io.shutdown()
        super.onDestroy()
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CASTER || resultCode != RESULT_OK) return
        val uri = data?.data ?: return
        val text = try {
            contentResolver.openInputStream(uri)?.use { it.readBytes().toString(Charsets.UTF_8) }
        } catch (_: Exception) {
            null
        }
        if (text == null || !WalkSettings.storeCasterFile(this, text)) {
            note.text = S("That caster file could not be read. RTK2go is still used.")
            return
        }
        note.text = ""
        WalkSettings.clearNtripMountPosition(this)
        val fix = lastFix
        if (fix != null) considerSearch(fix.latitude, fix.longitude)
    }

    private fun onFix(fix: Location) {
        lastFix = fix
        considerSearch(fix.latitude, fix.longitude)
    }

    private fun considerSearch(lat: Double, lon: Double) {
        showAccounts(lat, lon)
        if (searching) return
        if (!shouldSearchNtrip(this, lat, lon)) {
            paintStatus()
            return
        }
        searching = true
        paintStatus()
        io.execute {
            ensureNtripMount(applicationContext, lat, lon)
            runOnUiThread {
                searching = false
                if (isDestroyed) return@runOnUiThread
                paintStatus()
                showAccounts(lat, lon)
            }
        }
    }

    private fun paintStatus() {
        if (!::status.isInitialized) return
        val fine = granted(this, Manifest.permission.ACCESS_FINE_LOCATION)
        val providerOn = try {
            location?.isProviderEnabled(LocationManager.GPS_PROVIDER) == true
        } catch (_: Throwable) {
            false
        }
        val fix = lastFix
        val cfg = WalkSettings.ntrip(this)
        val mountLat = WalkSettings.ntripMountLat(this)
        val mountLon = WalkSettings.ntripMountLon(this)
        status.text = when {
            !fine -> S("Fine location denied")
            !providerOn -> S("GPS off")
            fix == null -> S("Waiting for a GPS fix.")
            searching -> S("Searching for a base.")
            cfg.mount.isNotBlank() && mountLat != null && mountLon != null -> {
                val km = haversineM(fix.latitude, fix.longitude, mountLat, mountLon) / 1000.0
                S("%1\$s on %2\$s, %3\$.0f km", cfg.mount, cfg.host, km)
            }
            WalkSettings.ntripSearchLat(this) != null -> S("Nothing usable is within 100 km.")
            else -> S("Waiting for a GPS fix.")
        }
    }

    private fun showAccounts(lat: Double, lon: Double) {
        if (!::accounts.isInitialized) return
        val entries = WalkSettings.loadCasterEntries(this)
        val key = entries.filter { it.auth == "account" && casterContains(lat, lon, it) }
            .joinToString(";") { "${it.host}:${it.port}:${it.signup}" }
        if (key == accountKey && accounts.childCount > 0) return
        accountKey = key
        accounts.removeAllViews()
        accountFields.clear()
        val signups = accountSignups(lat, lon, entries) { host -> WalkSettings.hasAccountPassword(this, host) }
        if (signups.isNotEmpty()) {
            accounts.addView(caption(S("This network needs an account. The search continues with casters that can already be used.")))
            for (entry in signups) {
                val link = entry.signup ?: continue
                accounts.addView(button(S("Sign up")) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
                    } catch (_: Throwable) {
                    }
                })
            }
        }
        for (entry in entries) {
            if (entry.auth != "account" || !casterContains(lat, lon, entry)) continue
            val stored = WalkSettings.accountLogin(this, entry.host)
            accounts.addView(caption(entry.host))
            val user = editBox(S("Username"), InputType.TYPE_CLASS_TEXT)
            user.setText(stored?.first.orEmpty())
            user.imeOptions = EditorInfo.IME_ACTION_DONE
            val password = editBox(S("Password"), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            password.setText(stored?.second.orEmpty())
            password.imeOptions = EditorInfo.IME_ACTION_DONE
            val group = AccountFieldGroup(entry.host, user, password, lat, lon)
            accountFields.add(group)
            val save = {
                WalkSettings.setAccountLogin(this, entry.host, user.text?.toString().orEmpty(), password.text?.toString().orEmpty())
                if (WalkSettings.ntrip(this).mount.isBlank()) WalkSettings.clearNtripSearchPlace(this)
                considerSearch(lat, lon)
            }
            user.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) save() }
            user.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) { save(); true } else false
            }
            password.setOnFocusChangeListener { _, hasFocus -> if (!hasFocus) save() }
            password.setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_DONE) { save(); true } else false
            }
            accounts.addView(user)
            accounts.addView(password)
        }
    }

    private fun saveSeconds(interval: EditText, shortest: EditText, intervalField: Boolean) {
        val floor = WalkConstants.NTRIP_MIN_INTERVAL_MS
        val shortSeconds = shortest.text?.toString()?.trim()?.toDoubleOrNull()
        val intervalSeconds = interval.text?.toString()?.trim()?.toDoubleOrNull()
        if (shortSeconds != null && shortSeconds.isFinite()) {
            val ms = (shortSeconds * 1000.0).toLong().coerceAtLeast(floor)
            WalkSettings.setNtripMinIntervalMs(this, ms)
            shortest.setText((ms / 1000L).toString())
        }
        if (intervalSeconds != null && intervalSeconds.isFinite()) {
            val min = WalkSettings.ntrip(this).minIntervalMs.coerceAtLeast(floor)
            val ms = (intervalSeconds * 1000.0).toLong().coerceAtLeast(min)
            WalkSettings.setNtripIntervalMs(this, ms)
            if (intervalField) interval.setText((ms / 1000L).toString())
        }
    }

    private fun secondsField(ms: Long): EditText {
        val edit = editBox("", InputType.TYPE_CLASS_NUMBER)
        edit.setText((ms / 1000L).toString())
        return edit
    }

    private fun pickCasterFile() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
        intent.addCategory(Intent.CATEGORY_OPENABLE)
        intent.type = "*/*"
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_CASTER)
        } catch (_: Throwable) {
            note.text = S("That caster file could not be read. RTK2go is still used.")
        }
    }

    private fun button(label: String, onClick: () -> Unit): Button {
        val view = Button(this)
        view.text = label
        view.styleTonal()
        val lp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
        val margin = (4 * resources.displayMetrics.density).toInt()
        lp.setMargins(0, margin, 0, margin)
        view.layoutParams = lp
        view.setOnClickListener { onClick() }
        return view
    }

    private fun caption(label: String): TextView {
        val view = TextView(this)
        view.text = label
        view.styleCaption()
        return view
    }

    private fun text(label: String): TextView {
        val view = TextView(this)
        view.text = label
        return view
    }

    companion object {
        private const val REQ_CASTER = 71
    }
}
