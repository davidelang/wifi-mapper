package com.davidlang.wifimapper

import android.content.Context
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.ConsumeParams
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryPurchasesParams
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * A tip recorded on this phone. Billing connects on Tip, or here to finish one of these records.
 * An ordinary open with no record does not connect.
 */
internal object TipRules {
    enum class State { STARTED, PENDING, PURCHASED }

    data class Record(val state: State, val tMs: Long, val token: String? = null)

    /** A STARTED record with no purchase found after this long was abandoned. */
    const val ABANDON_MS = 60L * 60L * 1000L

    fun needsCheck(r: Record?): Boolean = r != null

    enum class Action { ACKNOWLEDGE_AND_CONSUME, CONSUME, KEEP, CLEAR }

    /** One purchase as seen by queryPurchasesAsync. An empty list means nothing owned. */
    data class Seen(val purchased: Boolean, val pending: Boolean, val acknowledged: Boolean, val token: String)

    fun decide(r: Record?, seen: List<Seen>, nowMs: Long): List<Pair<Action, String?>> {
        if (r == null) return emptyList()
        val out = ArrayList<Pair<Action, String?>>()
        for (s in seen) {
            when {
                s.purchased && !s.acknowledged -> out.add(Action.ACKNOWLEDGE_AND_CONSUME to s.token)
                s.purchased -> out.add(Action.CONSUME to s.token)
            }
        }
        val anyPending = seen.any { it.pending }
        if (out.isEmpty()) {
            out.add(
                when {
                    anyPending -> Action.KEEP to null
                    r.state == State.STARTED && nowMs - r.tMs < ABANDON_MS -> Action.KEEP to null
                    r.state == State.PENDING && nowMs - r.tMs < ABANDON_MS -> Action.KEEP to null
                    else -> Action.CLEAR to null
                },
            )
        }
        return out
    }

    fun encode(r: Record): String = "${r.state.name}|${r.tMs}|${r.token.orEmpty()}"

    fun decode(s: String?): Record? {
        if (s.isNullOrBlank()) return null
        val p = s.split('|')
        val st = State.entries.firstOrNull { it.name == p.getOrNull(0) } ?: return null
        return Record(st, p.getOrNull(1)?.toLongOrNull() ?: 0L, p.getOrNull(2)?.takeIf { it.isNotEmpty() })
    }
}

internal object TipStore {
    private const val PREFS = "tips"
    private const val KEY = "tip_record"

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(ctx: Context): TipRules.Record? = TipRules.decode(prefs(ctx).getString(KEY, null))

    fun put(ctx: Context, r: TipRules.Record) {
        prefs(ctx).edit().putString(KEY, TipRules.encode(r)).apply()
    }

    fun clear(ctx: Context) {
        prefs(ctx).edit().remove(KEY).apply()
    }

    fun note(ctx: Context, p: Purchase) {
        val st = when (p.purchaseState) {
            Purchase.PurchaseState.PURCHASED -> TipRules.State.PURCHASED
            Purchase.PurchaseState.PENDING -> TipRules.State.PENDING
            else -> return
        }
        put(ctx, TipRules.Record(st, AppClock.wallMs(), p.purchaseToken))
    }
}

/** Connects only when a tip is already recorded. Queries owned products and finishes them. */
internal object TipReconciler {
    @Volatile
    private var running = false

    fun run(ctx0: Context) {
        val ctx = ctx0.applicationContext
        if (!TipRules.needsCheck(TipStore.get(ctx)) || running) return
        running = true
        val client = BillingClient.newBuilder(ctx)
            .setListener { _, _ -> }
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .build()
        fun done() {
            if (!running) return
            running = false
            runCatching { client.endConnection() }
        }
        try {
            client.startConnection(object : BillingClientStateListener {
                override fun onBillingSetupFinished(result: BillingResult) {
                    if (result.responseCode != BillingClient.BillingResponseCode.OK) return done()
                    val q = QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.INAPP).build()
                    client.queryPurchasesAsync(q) { r2, purchases ->
                        if (r2.responseCode != BillingClient.BillingResponseCode.OK) return@queryPurchasesAsync done()
                        val seen = purchases.map {
                            TipRules.Seen(
                                it.purchaseState == Purchase.PurchaseState.PURCHASED,
                                it.purchaseState == Purchase.PurchaseState.PENDING,
                                it.isAcknowledged,
                                it.purchaseToken,
                            )
                        }
                        val acts = TipRules.decide(TipStore.get(ctx), seen, AppClock.wallMs())
                        val outstanding = AtomicInteger(
                            acts.count {
                                it.first == TipRules.Action.ACKNOWLEDGE_AND_CONSUME ||
                                    it.first == TipRules.Action.CONSUME
                            },
                        )
                        if (outstanding.get() == 0) {
                            if (acts.any { it.first == TipRules.Action.CLEAR }) TipStore.clear(ctx)
                            return@queryPurchasesAsync done()
                        }
                        val allOk = AtomicBoolean(true)
                        for ((action, token) in acts) {
                            if (token == null) continue
                            val consume = {
                                client.consumeAsync(ConsumeParams.newBuilder().setPurchaseToken(token).build()) { r3, _ ->
                                    if (r3.responseCode != BillingClient.BillingResponseCode.OK) allOk.set(false)
                                    if (outstanding.decrementAndGet() == 0) {
                                        if (allOk.get()) TipStore.clear(ctx)
                                        done()
                                    }
                                }
                            }
                            if (action == TipRules.Action.ACKNOWLEDGE_AND_CONSUME) {
                                client.acknowledgePurchase(
                                    AcknowledgePurchaseParams.newBuilder().setPurchaseToken(token).build(),
                                ) { consume() }
                            } else if (action == TipRules.Action.CONSUME) {
                                consume()
                            }
                        }
                    }
                }

                override fun onBillingServiceDisconnected() {
                    done()
                }
            })
        } catch (_: Throwable) {
            done()
        }
    }
}
