package com.davidlang.wifimapper

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Button
import android.widget.TextView

class HelpActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.help)
        title = S("Help")
        findViewById<TextView>(R.id.title).text = S("Help")
        findViewById<TextView>(R.id.body).text = listOf(
            S("A run records the current level."),
            S("A level change is your choice."),
            S("A fast pressure change asks which level you are on and does not pick one."),
            S("Marks are optional and are not used to line the walk up."),
        ).joinToString("\n\n")
        findViewById<Button>(R.id.open_manual).apply {
            text = S("Manual")
            setOnClickListener {
                startActivity(Intent(this@HelpActivity, ManualActivity::class.java))
            }
        }
    }
}
