package com.davidlang.wifimapper

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.TextView

class AboutActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.about)
        title = S("About")
        findViewById<TextView>(R.id.title).text = S("Wi-Fi Mapper")
        findViewById<TextView>(R.id.version).text = S("Version %1\$s", versionName())
        findViewById<TextView>(R.id.body).text = S("The app records a walk on this phone as a file another phone can import.")
        findViewById<Button>(R.id.open_manual).apply {
            text = S("Manual")
            setOnClickListener {
                startActivity(Intent(this@AboutActivity, ManualActivity::class.java))
            }
        }
    }

    private fun versionName(): String {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            packageManager.getPackageInfo(packageName, 0)
        }
        return info.versionName ?: ""
    }
}
