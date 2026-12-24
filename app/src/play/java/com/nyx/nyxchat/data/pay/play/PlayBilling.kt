package com.nyx.nyxchat.data.pay.play

import android.app.Activity
import android.content.Context
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import com.android.billingclient.api.queryProductDetails
import com.android.billingclient.api.queryPurchasesAsync
import com.nyx.nyxchat.di.ApplicationScope
import com.nyx.nyxchat.domain.pay.HeldState
import com.nyx.nyxchat.domain.pay.IssueNow
import com.nyx.nyxchat.domain.pay.OfferPhase
import com.nyx.nyxchat.domain.pay.PayUiState
import com.nyx.nyxchat.domain.pay.PlanChoice
import com.nyx.nyxchat.domain.pay.PlayHolding
import com.nyx.nyxchat.domain.pay.PlayProducts
import com.nyx.nyxchat.domain.pay.PlayStore
import com.nyx.nyxchat.domain.pay.PurchaseOutcome
import com.nyx.nyxchat.domain.pay.Replacement
import com.nyx.nyxchat.domain.pay.RestoreResult
import com.nyx.nyxchat.domain.pay.StoreOffer
import com.nyx.nyxchat.domain.pay.basePlanOf
import com.nyx.nyxchat.domain.pay.heldSubscription
import com.nyx.nyxchat.domain.pay.planChoices
import com.nyx.nyxchat.domain.pay.replacementFor
import com.nyx.nyxchat.utils.logging.Logger
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.resume

/**
 * What Play does when it tells the app of a purchase: a completed one makes the engine issue at once,
 * and anything that changed what the account holds is announced to the screens. A pending purchase is
 * not paid, so it issues nothing. The app never acknowledges and never grants anything itself: the
 * issuer asks Play and acknowledges the purchase, and the engine makes sure it is shown a purchase
 * that is not acknowledged yet.
 */
internal class PurchaseUpdates(private val scope: CoroutineScope, private val issue: IssueNow, private val ui: PayUiState, private val changed: () -> Unit) {
    /** The plan of the last flow this install opened. Play never says the base plan of a purchase, so it is remembered when the purchase arrives. */
    @Volatile
    var opened: PlanChoice? = null

    /** The account had never subscribed when that flow was opened. */
    @Volatile
    var neverSubscribed = false

    @Volatile
    var boughtFirstFamily = false
        private set

    fun onUpdate(ok: Boolean, holdings: List<PlayHolding>) {
        if (!ok) return
        opened?.let { choice ->
            holdings.firstOrNull { choice.productId in it.products }?.let {
                ui.lastBasePlan = basePlanOf(choice.productId, choice.basePlanId, it.token)
                if (choice.family && neverSubscribed && it.state == HeldState.PURCHASED) boughtFirstFamily = true
            }
        }
        changed()
        if (holdings.any { it.state == HeldState.PURCHASED }) scope.launch { issue.now() }
    }
}

/**
 * Google Play Billing for the subscription. The client is built and connected on first use, which is
 * only ever after the PIN: nothing here reads the wallet, and the engine is reached through [IssueNow],
 * which builds it when a purchase arrives. No account or profile id is given to the billing flow, and
 * the purchase token leaves this class only as the credential [com.nyx.nyxchat.domain.pay.credentialsOf]
 * makes of it, for the issuer; it is stored nowhere and logged nowhere.
 */
@Singleton
class PlayBilling @Inject constructor(
    @ApplicationContext private val context: Context,
    private val issue: IssueNow,
    ui: PayUiState,
    @ApplicationScope private val scope: CoroutineScope,
) : PlayStore {
    private val _changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    override val changes: Flow<Unit> = _changes

    private val updates = PurchaseUpdates(scope, issue, ui) { _changes.tryEmit(Unit) }
    override val boughtFirstFamily: Boolean get() = updates.boughtFirstFamily
    private val connecting = Mutex()
    private var connection: Deferred<Boolean>? = null
    private var details: Map<String, ProductDetails> = emptyMap()

    private val client: BillingClient by lazy {
        BillingClient.newBuilder(context)
            .setListener { result, purchases -> updates.onUpdate(result.responseCode == BillingClient.BillingResponseCode.OK, purchases.orEmpty().map(::holdingOf)) }
            .enablePendingPurchases(PendingPurchasesParams.newBuilder().enableOneTimeProducts().build())
            .enableAutoServiceReconnection()
            .build()
    }

    /** One connect at a time, which outlives a caller that gives up: Play refuses a second start while the first is under way. */
    private suspend fun ready(): Boolean {
        if (client.isReady) return true
        val connect = connecting.withLock {
            connection?.takeIf { it.isActive } ?: scope.async { connect() }.also { connection = it }
        }
        return withTimeoutOrNull(CONNECT_MS) { connect.await() } ?: false
    }

    private suspend fun connect(): Boolean = suspendCancellableCoroutine { continuation ->
        client.startConnection(object : BillingClientStateListener {
            override fun onBillingSetupFinished(result: BillingResult) {
                if (continuation.isActive) continuation.resume(result.responseCode == BillingClient.BillingResponseCode.OK)
            }

            override fun onBillingServiceDisconnected() {
                if (continuation.isActive) continuation.resume(false)
            }
        })
    }

    override suspend fun holdings(): List<PlayHolding>? {
        if (!ready()) return null
        val result = client.queryPurchasesAsync(QueryPurchasesParams.newBuilder().setProductType(BillingClient.ProductType.SUBS).build())
        if (result.billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
            Logger.d(TAG, "Purchases not read: ${result.billingResult.responseCode}")
            return null
        }
        return result.purchasesList.map(::holdingOf)
    }

    override suspend fun choices(): List<PlanChoice> {
        if (!ready()) return emptyList()
        val products = PlayProducts.ALL.map { QueryProductDetailsParams.Product.newBuilder().setProductId(it).setProductType(BillingClient.ProductType.SUBS).build() }
        val result = client.queryProductDetails(QueryProductDetailsParams.newBuilder().setProductList(products).build())
        if (result.billingResult.responseCode != BillingClient.BillingResponseCode.OK) return emptyList()
        val found = result.productDetailsList.orEmpty()
        details = found.associateBy { it.productId }
        return planChoices(found.flatMap(::offersOf))
    }

    override suspend fun purchase(activity: Activity, choice: PlanChoice, replace: Boolean): PurchaseOutcome {
        val product = details[choice.productId] ?: return PurchaseOutcome.UNAVAILABLE
        if (!ready()) return PurchaseOutcome.UNAVAILABLE
        // Read now, not when the plans were drawn: a subscription bought beside one held would be paid for twice
        val held = heldSubscription(holdings() ?: return PurchaseOutcome.UNAVAILABLE)
        if (!replace && held != null) return PurchaseOutcome.ALREADY_OWNED
        val line = BillingFlowParams.ProductDetailsParams.newBuilder().setProductDetails(product).setOfferToken(if (replace) choice.baseToken else choice.offerToken)
        val flow = BillingFlowParams.newBuilder()
        if (replace) {
            // The token goes only into this flow: it is kept nowhere and logged nowhere
            val old = held?.takeIf { it.autoRenewing } ?: return PurchaseOutcome.UNAVAILABLE
            val oldProduct = old.products.first { it in PlayProducts.ALL }
            line.setSubscriptionProductReplacementParams(
                BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.newBuilder()
                    .setOldProductId(oldProduct)
                    .setReplacementMode(replacementModeOf(replacementFor(oldProduct, choice.productId)))
                    .build(),
            )
            flow.setSubscriptionUpdateParams(BillingFlowParams.SubscriptionUpdateParams.newBuilder().setOldPurchaseToken(old.token).build())
        }
        val params = flow.setProductDetailsParamsList(listOf(line.build())).build()
        updates.opened = choice
        // Play lists the free month only to an account that never subscribed
        updates.neverSubscribed = held == null && planChoices(details.values.flatMap(::offersOf)).any { it.freeTrial }
        return when (client.launchBillingFlow(activity, params).responseCode) {
            BillingClient.BillingResponseCode.OK -> PurchaseOutcome.STARTED
            BillingClient.BillingResponseCode.USER_CANCELED -> PurchaseOutcome.CANCELED
            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> PurchaseOutcome.ALREADY_OWNED
            else -> PurchaseOutcome.UNAVAILABLE
        }
    }

    override suspend fun restore(): RestoreResult {
        _changes.tryEmit(Unit)
        val held = holdings() ?: return RestoreResult.UNREACHABLE
        if (held.none { it.state == HeldState.PURCHASED }) return RestoreResult.NOTHING
        scope.launch { issue.now() }
        return RestoreResult.RESTORED
    }

    private companion object {
        const val TAG = "PlayBilling"
        const val CONNECT_MS = 15_000L

        // The constants of the replacement params: the older annotation of the same name has other numbers
        fun replacementModeOf(mode: Replacement): Int = when (mode) {
            Replacement.WITHOUT_PRORATION -> BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.ReplacementMode.WITHOUT_PRORATION
            Replacement.WITH_TIME_PRORATION -> BillingFlowParams.ProductDetailsParams.SubscriptionProductReplacementParams.ReplacementMode.WITH_TIME_PRORATION
        }

        fun holdingOf(purchase: Purchase) = PlayHolding(
            products = purchase.products,
            state = when (purchase.purchaseState) {
                Purchase.PurchaseState.PURCHASED -> HeldState.PURCHASED
                Purchase.PurchaseState.PENDING -> HeldState.PENDING
                else -> HeldState.OTHER
            },
            autoRenewing = purchase.isAutoRenewing,
            token = purchase.purchaseToken,
            acknowledged = purchase.isAcknowledged,
        )

        fun offersOf(product: ProductDetails): List<StoreOffer> = product.subscriptionOfferDetails.orEmpty().map { offer ->
            StoreOffer(
                productId = product.productId,
                basePlanId = offer.basePlanId,
                offerId = offer.offerId,
                token = offer.offerToken,
                phases = offer.pricingPhases.pricingPhaseList.map { OfferPhase(it.formattedPrice, it.billingPeriod, it.priceAmountMicros) },
            )
        }
    }
}
