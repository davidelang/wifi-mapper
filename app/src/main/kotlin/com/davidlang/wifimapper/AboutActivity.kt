package com.davidlang.wifimapper

import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams

class AboutActivity : Activity() {
    private var billing: BillingClient? = null
    private lateinit var tipButton: Button
    private lateinit var tipChoices: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.about)
        applySystemBarInsets()
        title = S("About")
        findViewById<Button>(R.id.back)?.apply {
            text = S("Back")
            styleTonal()
            setOnClickListener { finish() }
        }
        findViewById<TextView>(R.id.app_bar_title)?.text = S("About")
        findViewById<TextView>(R.id.title).text = S("Wi-Fi Mapper")
        findViewById<TextView>(R.id.version).text = S("Version %1\$s", versionName())
        findViewById<TextView>(R.id.body).text = S("The app records a walk on this phone as a file another phone can import.")
        tipButton = findViewById(R.id.tip)
        tipButton.text = S("Tip")
        tipButton.stylePrimary()
        tipButton.setOnClickListener { onTipClicked() }
        tipChoices = findViewById(R.id.tip_choices)
        findViewById<Button>(R.id.open_manual).apply {
            text = S("Manual")
            styleTonal()
            setOnClickListener {
                startActivity(
                    Intent(this@AboutActivity, ManualActivity::class.java)
                        .putExtra(MANUAL_SECTION, "Privacy"),
                )
            }
        }
    }

    override fun onDestroy() {
        billing?.endConnection()
        billing = null
        super.onDestroy()
    }

    private fun onTipClicked() {
        val client = billing
        if (client == null) {
            connectBilling()
            return
        }
        if (!client.isReady) {
            billing?.endConnection()
            billing = null
            connectBilling()
            return
        }
        queryTips(client)
    }

    private fun connectBilling() {
        val client = BillingClient.newBuilder(this)
            .setListener { result, purchases ->
                when (result.responseCode) {
                    BillingClient.BillingResponseCode.OK -> purchases?.forEach {
                        TipStore.note(this, it)
                        finishTip(it)
                    }
                    BillingClient.BillingResponseCode.USER_CANCELED -> {
                        if (TipStore.get(this)?.state == TipRules.State.STARTED) TipStore.clear(this)
                    }
                    else -> Unit
                }
            }
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .build()
        billing = client
        try {
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                        queryTips(client)
                        queryOwned(client)
                    } else {
                        runOnUiThread { showTipsUnavailable() }
                    }
                }

                override fun onBillingServiceDisconnected() {}
            })
        } catch (_: Throwable) {
            showTipsUnavailable()
        }
    }

    private fun queryTips(client: BillingClient) {
        val products = TIP_IDS.map { id ->
            QueryProductDetailsParams.Product.newBuilder()
                .setProductId(id)
                .setProductType(BillingClient.ProductType.INAPP)
                .build()
        }
        val params = QueryProductDetailsParams.newBuilder().setProductList(products).build()
        client.queryProductDetailsAsync(params) { result, queryResult ->
            val details = queryResult.productDetailsList.orEmpty()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (result.responseCode != BillingClient.BillingResponseCode.OK || details.isEmpty()) {
                    showTipsUnavailable()
                } else {
                    tipButton.text = S("Tip")
                    showTipProducts(details)
                }
            }
        }
    }

    private fun queryOwned(client: BillingClient) {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        client.queryPurchasesAsync(params) { result, purchases ->
            if (result.responseCode == BillingClient.BillingResponseCode.OK) {
                purchases.forEach { finishTip(it) }
            }
        }
    }

    private fun showTipsUnavailable() {
        tipChoices.removeAllViews()
        tipButton.text = S("Tips are on the Play Store version")
    }

    private fun showTipProducts(details: List<ProductDetails>) {
        tipChoices.removeAllViews()
        for (item in details) {
            val choice = Button(this)
            choice.text = item.name.ifBlank { item.productId }
            choice.styleTonal()
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            lp.topMargin = (6 * resources.displayMetrics.density).toInt()
            choice.layoutParams = lp
            choice.setOnClickListener { launchTip(item) }
            tipChoices.addView(choice)
        }
    }

    private fun launchTip(details: ProductDetails) {
        val client = billing ?: return
        val offer = details.oneTimePurchaseOfferDetailsList?.firstOrNull()?.offerToken
            ?: details.oneTimePurchaseOfferDetails?.offerToken
        val productBuilder = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(details)
        if (!offer.isNullOrBlank()) productBuilder.setOfferToken(offer)
        val flow = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productBuilder.build()))
            .build()
        TipStore.put(this, TipRules.Record(TipRules.State.STARTED, AppClock.wallMs()))
        val result = client.launchBillingFlow(this, flow)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            if (TipStore.get(this)?.state == TipRules.State.STARTED) TipStore.clear(this)
            runOnUiThread { showTipsUnavailable() }
        }
    }

    private fun finishTip(purchase: Purchase) {
        if (purchase.purchaseState != Purchase.PurchaseState.PURCHASED) return
        val client = billing ?: return
        val token = purchase.purchaseToken
        val consume = {
            val params = ConsumeParams.newBuilder().setPurchaseToken(token).build()
            client.consumeAsync(params) { result, _ ->
                if (result.responseCode == BillingClient.BillingResponseCode.OK) TipStore.clear(this)
            }
        }
        if (purchase.isAcknowledged) {
            consume()
            return
        }
        val ack = AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build()
        client.acknowledgePurchase(ack) { consume() }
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

    private companion object {
        val TIP_IDS = listOf("tip_small", "tip_medium", "tip_large")
    }
}
