package com.davidlang.wifimapper

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.Button
import android.widget.ScrollView
import android.widget.TextView
import java.io.IOException

internal const val MANUAL_SECTION = "manual_section"

// Empty hides both web actions. The reader does not upload the manual.
internal const val MANUAL_LANGUAGE_URL = ""
internal const val MANUAL_TRANSLATE_URL = ""

class ManualActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.manual)
        applySystemBarInsets()
        title = S("Manual")
        findViewById<Button>(R.id.back)?.apply {
            text = S("Back")
            styleTonal()
            setOnClickListener { finish() }
        }
        findViewById<TextView>(R.id.app_bar_title)?.text = S("Manual")
        val body = findViewById<TextView>(R.id.body)
        body.text = readBundledManual() ?: S("The manual could not be read.")
        val section = intent.getStringExtra(MANUAL_SECTION)
        if (!section.isNullOrEmpty()) AppClock.post(body) { scrollToSection(body, section) }
        val language = findViewById<Button>(R.id.language_web)
        language.text = S("This language on the web")
        language.styleTonal()
        val showLanguage = MANUAL_LANGUAGE_URL.isNotEmpty() && !englishLocale()
        language.visibility = if (showLanguage) View.VISIBLE else View.GONE
        if (showLanguage) {
            language.setOnClickListener { openWeb(MANUAL_LANGUAGE_URL) }
        }
        val translate = findViewById<Button>(R.id.translate_latest)
        translate.text = S("Translate the latest English")
        translate.styleTonal()
        val showTranslate = MANUAL_TRANSLATE_URL.isNotEmpty()
        translate.visibility = if (showTranslate) View.VISIBLE else View.GONE
        if (showTranslate) {
            translate.setOnClickListener { openWeb(MANUAL_TRANSLATE_URL) }
        }
    }

    private fun englishLocale(): Boolean {
        val locale = if (android.os.Build.VERSION.SDK_INT >= 24) {
            resources.configuration.locales[0]
        } else {
            @Suppress("DEPRECATION")
            resources.configuration.locale
        }
        return locale?.language?.equals("en", ignoreCase = true) == true
    }

    private fun readBundledManual(): String? {
        return try {
            assets.open("manual/manual.md").bufferedReader(Charsets.UTF_8).use { it.readText() }
        } catch (_: IOException) {
            null
        }
    }

    private fun scrollToSection(body: TextView, section: String, retry: Boolean = true) {
        val at = body.text?.toString()?.indexOf("# $section") ?: -1
        if (at < 0) return
        val layout = body.layout
        if (layout == null) {
            if (retry) AppClock.post(body) { scrollToSection(body, section, retry = false) }
            return
        }
        val top = layout.getLineTop(layout.getLineForOffset(at))
        (body.parent as? ScrollView)?.scrollTo(0, top)
    }

    private fun openWeb(url: String) {
        if (url.isEmpty()) return
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (_: ActivityNotFoundException) {
            findViewById<TextView>(R.id.body).text = S("No app can open %1\$s", url)
        }
    }
}
