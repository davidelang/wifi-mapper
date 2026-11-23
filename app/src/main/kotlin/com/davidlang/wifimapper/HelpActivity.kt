package com.davidlang.wifimapper

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView

class HelpActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.help)
        applySystemBarInsets()
        title = S("Help")
        findViewById<Button>(R.id.back)?.apply {
            text = S("Back")
            styleTonal()
            setOnClickListener { finish() }
        }
        findViewById<TextView>(R.id.app_bar_title)?.text = S("Help")
        findViewById<TextView>(R.id.title).text = S("Help")
        findViewById<TextView>(R.id.body).text = listOf(
            S("A run records the current level."),
            S("A level change is your choice."),
            S("A fast pressure change asks which level you are on and does not pick one."),
            S("Marks are optional. The same mark label in two walks lines those walks up, and a mark can name a BSSID."),
            S("The screen turns red when the camera, steps, and a fresh accurate GPS fix are all unavailable. Go back to a good position and continue. The app does not fill the gap."),
            S("Before Start, pick one venue file for the level, or None. The list shows the name, the date, and the source. None uses no saved positions. Several files require a choice."),
            S("I am at an AP searches, then asks you to confirm. Stand so your body does not block the access point. Leaving the search stores no mark."),
            S("Record Bluetooth devices we hear records devices and does not turn Bluetooth off."),
        ).joinToString("\n\n")
        val notice = findViewById<TextView>(R.id.notice)
        findViewById<Button>(R.id.send_report).apply {
            text = S("Send debug report")
            stylePrimary()
            setOnClickListener {
                if (sendDebugReport()) notice.text = "" else notice.text = S("No email app was found.")
            }
        }
        findViewById<Button>(R.id.open_manual).apply {
            text = S("Manual")
            styleTonal()
            setOnClickListener {
                startActivity(
                    Intent(this@HelpActivity, ManualActivity::class.java)
                        .putExtra(MANUAL_SECTION, "Privacy"),
                )
            }
        }
    }

    /** Version and device fields only. No location, BSSID, walk file, or device id. */
    private fun debugBody(): String = S(
        "Version name: %1\$s\nVersion code: %2\$s\nAndroid release: %3\$s\nSDK: %4\$d\nManufacturer: %5\$s\nModel: %6\$s\nABIs: %7\$s\n\n--- Your message below ---",
        versionName(),
        versionCode(),
        Build.VERSION.RELEASE,
        Build.VERSION.SDK_INT,
        Build.MANUFACTURER,
        Build.MODEL,
        Build.SUPPORTED_ABIS.joinToString(", "),
    )

    private fun sendDebugReport(): Boolean {
        val subject = S("Wi-Fi Mapper debug report")
        val body = debugBody()
        // mailto is an opaque URI; appendQueryParameter throws. Keep '+' in the address.
        val address = DEBUG_ADDRESS.replace("+", "%2B")
        val uri = Uri.parse(
            "mailto:$address?subject=${Uri.encode(subject)}&body=${Uri.encode(body)}",
        )
        val sendTo = Intent(Intent.ACTION_SENDTO, uri).apply {
            putExtra(Intent.EXTRA_EMAIL, arrayOf(DEBUG_ADDRESS))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        if (startExternal(sendTo)) return true
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "message/rfc822"
            putExtra(Intent.EXTRA_EMAIL, arrayOf(DEBUG_ADDRESS))
            putExtra(Intent.EXTRA_SUBJECT, subject)
            putExtra(Intent.EXTRA_TEXT, body)
        }
        return startExternal(send)
    }

    private fun startExternal(intent: Intent): Boolean = try {
        startActivity(intent)
        true
    } catch (_: ActivityNotFoundException) {
        false
    }

    private fun packageInfo() = if (Build.VERSION.SDK_INT >= 33) {
        packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
    } else {
        @Suppress("DEPRECATION")
        packageManager.getPackageInfo(packageName, 0)
    }

    private fun versionName(): String = packageInfo().versionName ?: ""

    private fun versionCode(): String {
        val info = packageInfo()
        return if (Build.VERSION.SDK_INT >= 28) {
            info.longVersionCode.toString()
        } else {
            @Suppress("DEPRECATION")
            info.versionCode.toString()
        }
    }

    private companion object {
        const val DEBUG_ADDRESS = "david+wifi-mapper@lang.hm"
    }
}

internal fun Activity.applySystemBarInsets() {
    val root = findViewById<android.view.View>(android.R.id.content)
    androidx.core.view.WindowCompat.getInsetsController(window, root).apply {
        isAppearanceLightStatusBars = true
        isAppearanceLightNavigationBars = true
    }
    androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
        val bars = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars())
        view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
        insets
    }
    androidx.core.view.ViewCompat.requestApplyInsets(root)
}
