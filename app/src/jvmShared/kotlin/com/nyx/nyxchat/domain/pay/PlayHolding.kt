package com.nyx.nyxchat.domain.pay

import java.security.MessageDigest

/** The two products of the subscription: one person, or a family of up to five. */
object PlayProducts {
    const val SOLO = "nyx"
    const val FAMILY = "nyx_family"
    val ALL = listOf(SOLO, FAMILY)
}

enum class HeldState { PURCHASED, PENDING, OTHER }

/**
 * A purchase Play reports for this account. [token] is the proof the issuer asks Play about: it is
 * never stored, never logged, so [toString] names neither it nor the products.
 */
class PlayHolding(val products: List<String>, val state: HeldState, val autoRenewing: Boolean, val token: String, val acknowledged: Boolean = true) {
    override fun toString(): String = "PlayHolding(state=$state)"
}

/** The subscription of ours the account holds: of two, the one that renews, then the family one. */
fun heldSubscription(holdings: List<PlayHolding>): PlayHolding? = holdings
    .filter { it.state == HeldState.PURCHASED && it.products.any { id -> id in PlayProducts.ALL } }
    .sortedWith(compareByDescending<PlayHolding> { it.autoRenewing }.thenByDescending { PlayProducts.FAMILY in it.products })
    .firstOrNull()

/**
 * The credentials the issuer may take from the holdings: only a completed purchase of one of our products; a pending one is not paid yet.
 * A purchase not yet acknowledged comes first and says so, because the issuer acknowledges it while it checks it, and Play refunds it after three days.
 */
fun credentialsOf(holdings: List<PlayHolding>): List<Credential> = holdings
    .filter { it.state == HeldState.PURCHASED && it.products.any { id -> id in PlayProducts.ALL } }
    .sortedBy { it.acknowledged }
    .map { Credential(PLAY_KIND, it.token, unacknowledged = !it.acknowledged) }

const val PLAY_KIND = "play"

/** One price phase of an offer, as the store formats it. */
class OfferPhase(val formattedPrice: String, val billingPeriod: String, val priceMicros: Long) {
    val free: Boolean get() = priceMicros == 0L
}

/** An offer of a base plan the store lists for this account; [token] goes to the billing flow. */
class StoreOffer(val productId: String, val basePlanId: String, val offerId: String?, val token: String, val phases: List<OfferPhase>) {
    override fun toString(): String = "StoreOffer($productId/$basePlanId, offer=$offerId)"
}

/**
 * What the paywall shows for a base plan: the price after any free phase, and whether the first month is free.
 * [baseToken] buys it without the free month, which a change of plan never gives.
 */
class PlanChoice(
    val productId: String,
    val basePlanId: String,
    val offerToken: String,
    val formattedPrice: String,
    val billingPeriod: String,
    val freeTrial: Boolean,
    val baseToken: String = offerToken,
) {
    val family: Boolean get() = productId == PlayProducts.FAMILY

    override fun toString(): String = "PlanChoice($productId/$basePlanId, trial=$freeTrial)"
}

/**
 * One choice for each base plan of the offers the store lists. The offer with a free phase is used
 * when the store lists one, which it does only for an account that is eligible; otherwise the plain
 * base offer. A base plan with neither is left out, and so is a foreign product. The solo plans come
 * first and the longest period leads, so the paywall opens on the yearly plan.
 */
fun planChoices(offers: List<StoreOffer>): List<PlanChoice> = offers
    .filter { it.productId in PlayProducts.ALL }
    .groupBy { it.productId to it.basePlanId }
    .mapNotNull { (_, group) ->
        val base = group.firstOrNull { it.offerId == null }
        val chosen = group.firstOrNull { offer -> offer.phases.firstOrNull()?.free == true } ?: base ?: return@mapNotNull null
        val recurring = chosen.phases.lastOrNull() ?: return@mapNotNull null
        PlanChoice(chosen.productId, chosen.basePlanId, chosen.token, recurring.formattedPrice, recurring.billingPeriod, freeTrial = chosen.phases.first().free, baseToken = (base ?: chosen).token)
    }
    .sortedWith(compareBy<PlanChoice> { it.family }.thenByDescending { it.billingPeriod })

/**
 * Whether the Play account subscribed before. Play lists the free month only to an account that never did, so solo plans
 * without it tell of an old subscription even on a new install, which remembers none itself.
 */
fun subscribedBefore(choices: List<PlanChoice>): Boolean = choices.any { !it.family } && choices.none { it.freeTrial }

/** How a billing flow ended, for the paywall. */
enum class PurchaseOutcome { STARTED, CANCELED, UNAVAILABLE, ALREADY_OWNED }

/** How Play settles the money of a plan change. */
enum class Replacement { WITHOUT_PRORATION, WITH_TIME_PRORATION }

/**
 * The same product (monthly to yearly and back) changes with no charge today, the new price starting at the next renewal,
 * which is the only mode Play allows there that charges nothing now. Another product (personal to family and back) turns what
 * was paid into time, so nobody gets the family plan for free and nobody loses money.
 */
fun replacementFor(heldProduct: String, wantedProduct: String): Replacement = if (heldProduct == wantedProduct) Replacement.WITHOUT_PRORATION else Replacement.WITH_TIME_PRORATION

/** The base plan of the purchase [token], as it is remembered: with a fingerprint of the token, so it says nothing of any other purchase. */
fun basePlanOf(productId: String, basePlanId: String, token: String): String {
    val fingerprint = MessageDigest.getInstance("SHA-256").digest(token.toByteArray()).take(8).joinToString("") { "%02x".format(it) }
    return "$productId/$basePlanId#$fingerprint"
}

/**
 * What the change-plan paywall may offer: every plan but the one held now. Play names the product of a purchase, not its
 * base plan, so a solo plan is left out only when this install made the purchase held and remembers its base plan in
 * [lastBase]; otherwise both stay.
 */
fun choicesToChange(choices: List<PlanChoice>, held: PlayHolding, lastBase: String?): List<PlanChoice> {
    val product = held.products.firstOrNull { it in PlayProducts.ALL } ?: return choices
    return choices.filterNot { choice ->
        choice.productId == product && (choice.family || basePlanOf(product, choice.basePlanId, held.token) == lastBase)
    }
}
