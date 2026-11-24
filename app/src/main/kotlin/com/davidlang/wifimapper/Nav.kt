package com.davidlang.wifimapper

import android.app.Activity
import android.content.Intent
import android.view.View
import android.widget.Button
import android.widget.TextView

internal fun Activity.wireDrawer() {
    findViewById<TextView>(R.id.nav_title)?.text = S("Wi-Fi Mapper")
    findViewById<Button>(R.id.nav_menu).apply {
        styleIconButton(R.drawable.ic_menu)
        contentDescription = S("Menu")
        setOnClickListener { openDrawer() }
    }
    findViewById<Button>(R.id.nav_prepare).apply {
        text = S("Prepare")
        setOnClickListener { goPage("prepare") }
    }
    findViewById<Button>(R.id.nav_walk).apply {
        text = S("Walk")
        setOnClickListener { goPage("walk") }
    }
    findViewById<Button>(R.id.nav_review).apply {
        text = S("Review")
        setOnClickListener { goPage("review") }
    }
    findViewById<Button>(R.id.nav_settings).apply {
        text = S("Settings")
        setOnClickListener { goPage("settings") }
    }
    findViewById<Button>(R.id.nav_help).apply {
        text = S("Help")
        setOnClickListener {
            closeDrawer()
            (this@wireDrawer as? RecordingActivity)?.navigatingInternal = true
            startActivity(Intent(this@wireDrawer, HelpActivity::class.java))
        }
    }
    findViewById<Button>(R.id.nav_about).apply {
        text = S("About")
        setOnClickListener {
            closeDrawer()
            (this@wireDrawer as? RecordingActivity)?.navigatingInternal = true
            startActivity(Intent(this@wireDrawer, AboutActivity::class.java))
        }
    }
    findViewById<Button>(R.id.nav_exit)?.apply {
        text = S("Exit")
        setOnClickListener {
            closeDrawer()
            if (this@wireDrawer is RecordingActivity) {
                requestExit()
            } else {
                val intent = Intent(this@wireDrawer, RecordingActivity::class.java).setAction(RecordingService.ACTION_EXIT)
                startActivity(intent)
            }
        }
    }
    findViewById<View>(R.id.drawer_scrim).setOnClickListener { closeDrawer() }
    val initialPage = when (this) {
        is LevelMapActivity -> "review"
        is HelpActivity -> "help"
        is AboutActivity -> "about"
        else -> "walk"
    }
    highlightNavDrawer(initialPage)
}

internal fun Activity.highlightNavDrawer(activePage: String) {
    findViewById<Button>(R.id.nav_walk)?.styleNavItem(activePage == "walk")
    findViewById<Button>(R.id.nav_prepare)?.styleNavItem(activePage == "prepare")
    findViewById<Button>(R.id.nav_review)?.styleNavItem(activePage == "review")
    findViewById<Button>(R.id.nav_settings)?.styleNavItem(activePage == "settings")
    findViewById<Button>(R.id.nav_help)?.styleNavItem(activePage == "help")
    findViewById<Button>(R.id.nav_about)?.styleNavItem(activePage == "about")
}

internal fun Activity.openDrawer() {
    findViewById<View>(R.id.nav_drawer).visibility = View.VISIBLE
    findViewById<View>(R.id.drawer_scrim).visibility = View.VISIBLE
}

internal fun Activity.closeDrawer() {
    findViewById<View>(R.id.nav_drawer).visibility = View.GONE
    findViewById<View>(R.id.drawer_scrim).visibility = View.GONE
}

private fun Activity.goPage(page: String) {
    closeDrawer()
    highlightNavDrawer(page)
    when (page) {
        "review" -> {
            if (this is LevelMapActivity) return
            (this as? RecordingActivity)?.navigatingInternal = true
            startActivity(Intent(this, LevelMapActivity::class.java))
        }
        else -> {
            if (this is RecordingActivity) {
                showNamedPage(page)
                return
            }
            val intent = Intent(this, RecordingActivity::class.java)
            intent.putExtra(RecordingActivity.EXTRA_PAGE, page)
            intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            startActivity(intent)
        }
    }
}
