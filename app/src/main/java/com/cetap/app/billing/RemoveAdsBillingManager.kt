package com.cetap.app.billing

import android.app.Activity
import android.content.Context
import androidx.core.content.edit
import com.android.billingclient.api.AcknowledgePurchaseParams
import com.android.billingclient.api.BillingClient
import com.android.billingclient.api.BillingClientStateListener
import com.android.billingclient.api.BillingFlowParams
import com.android.billingclient.api.BillingResult
import com.android.billingclient.api.PendingPurchasesParams
import com.android.billingclient.api.ProductDetails
import com.android.billingclient.api.Purchase
import com.android.billingclient.api.PurchasesUpdatedListener
import com.android.billingclient.api.QueryProductDetailsParams
import com.android.billingclient.api.QueryPurchasesParams
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

enum class RemoveAdsPlan {
    MONTHLY,
    LIFETIME
}

enum class BillingMessage {
    PURCHASE_SUCCESS,
    PURCHASE_PENDING,
    RESTORE_SUCCESS,
    RESTORE_NOT_FOUND,
    PRODUCT_UNAVAILABLE,
    BILLING_UNAVAILABLE,
    PURCHASE_ERROR
}

data class BillingUiState(
    val hasActiveSubscription: Boolean = false,
    val hasLifetimePurchase: Boolean = false,
    val formattedMonthlyPrice: String? = null,
    val formattedLifetimePrice: String? = null,
    val isLoadingProduct: Boolean = false,
    val purchasingPlan: RemoveAdsPlan? = null,
    val isRestoring: Boolean = false,
    val isPendingPurchase: Boolean = false,
    val statusMessage: BillingMessage? = null
) {
    val isPurchasing: Boolean
        get() = purchasingPlan != null

    val adsRemoved: Boolean
        get() = hasActiveSubscription || hasLifetimePurchase
}

/**
 * Pure resolution result derived from Google Play purchase records for
 * monthly subscription and/or lifetime one-time purchase entitlements.
 */
data class PurchaseEntitlementResult(
    val isPurchased: Boolean,
    val isPending: Boolean,
    val unacknowledgedTokens: List<String>
)

data class PurchaseSnapshot(
    val productIds: List<String>,
    val isPurchased: Boolean,
    val isPending: Boolean,
    val isAcknowledged: Boolean,
    val purchaseToken: String
)

internal object RemoveAdsEntitlementEvaluator {
    fun evaluate(
        purchases: List<Purchase>,
        productIds: Set<String> = RemoveAdsBillingManager.ENTITLEMENT_PRODUCT_IDS
    ): PurchaseEntitlementResult {
        val snapshots = purchases.map { purchase ->
            PurchaseSnapshot(
                productIds = purchase.productsList.map { it.productId },
                isPurchased = purchase.purchaseState == Purchase.PurchaseState.PURCHASED,
                isPending = purchase.purchaseState == Purchase.PurchaseState.PENDING,
                isAcknowledged = purchase.isAcknowledged,
                purchaseToken = purchase.purchaseToken
            )
        }
        return evaluateSnapshots(snapshots, productIds)
    }

    fun evaluateSnapshots(
        snapshots: List<PurchaseSnapshot>,
        productIds: Set<String> = RemoveAdsBillingManager.ENTITLEMENT_PRODUCT_IDS
    ): PurchaseEntitlementResult {
        val matchingPurchases = snapshots.filter { snapshot ->
            snapshot.productIds.any { it in productIds }
        }

        val purchased = matchingPurchases.filter { it.isPurchased }
        val hasPending = matchingPurchases.any { it.isPending }
        val tokensToAcknowledge = purchased
            .filter { !it.isAcknowledged }
            .map { it.purchaseToken }

        return PurchaseEntitlementResult(
            isPurchased = purchased.isNotEmpty(),
            isPending = hasPending && purchased.isEmpty(),
            unacknowledgedTokens = tokensToAcknowledge
        )
    }
}

/**
 * Manages both "Remove Ads" Google Play offerings:
 * - Monthly subscription (`remove_ads_monthly` / base plan `monthly`, R$ 9,99/month)
 * - Lifetime one-time product (`remove_ads_lifetime`, R$ 100,00 — also supports lifetime promo codes)
 *
 * Handles automatic acknowledgment and purchase restoration for both product types.
 */
class RemoveAdsBillingManager(context: Context) : PurchasesUpdatedListener {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _uiState = MutableStateFlow(
        BillingUiState(
            hasActiveSubscription = prefs.getBoolean(KEY_SUBSCRIPTION_ACTIVE, false),
            hasLifetimePurchase = prefs.getBoolean(KEY_LIFETIME_ACTIVE, false)
        )
    )
    val uiState: StateFlow<BillingUiState> = _uiState.asStateFlow()

    @Volatile
    private var cachedSubProductDetails: ProductDetails? = null

    @Volatile
    private var cachedSubOfferToken: String? = null

    @Volatile
    private var cachedLifetimeProductDetails: ProductDetails? = null

    @Volatile
    private var cachedLifetimeOfferToken: String? = null

    private val billingClient: BillingClient = BillingClient.newBuilder(appContext)
        .setListener(this)
        .enablePendingPurchases(
            PendingPurchasesParams.newBuilder()
                .enableOneTimeProducts()
                .enablePrepaidPlans()
                .build()
        )
        .enableAutoServiceReconnection()
        .build()

    fun start() {
        if (billingClient.isReady) {
            queryAllProductDetails()
            queryExistingPurchases(showRestoreFeedback = false)
            return
        }

        _uiState.update { it.copy(isLoadingProduct = true) }
        billingClient.startConnection(
            object : BillingClientStateListener {
                override fun onBillingSetupFinished(billingResult: BillingResult) {
                    if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                        queryAllProductDetails()
                        queryExistingPurchases(showRestoreFeedback = false)
                    } else {
                        _uiState.update {
                            it.copy(
                                isLoadingProduct = false,
                                statusMessage = if (
                                    billingResult.responseCode ==
                                    BillingClient.BillingResponseCode.BILLING_UNAVAILABLE
                                ) {
                                    BillingMessage.BILLING_UNAVAILABLE
                                } else {
                                    it.statusMessage
                                }
                            )
                        }
                    }
                }

                override fun onBillingServiceDisconnected() {
                    // Auto-reconnection is enabled via enableAutoServiceReconnection().
                }
            }
        )
    }

    fun refreshPurchases() {
        if (billingClient.isReady) {
            queryExistingPurchases(showRestoreFeedback = false)
        }
    }

    fun restorePurchases() {
        _uiState.update { it.copy(isRestoring = true, statusMessage = null) }
        if (!billingClient.isReady) {
            start()
            _uiState.update {
                it.copy(
                    isRestoring = false,
                    statusMessage = BillingMessage.BILLING_UNAVAILABLE
                )
            }
            return
        }
        queryExistingPurchases(showRestoreFeedback = true)
    }

    fun launchPurchaseFlow(activity: Activity, plan: RemoveAdsPlan = RemoveAdsPlan.MONTHLY) {
        val productDetails: ProductDetails?
        val offerToken: String?
        val requiresOfferToken: Boolean

        when (plan) {
            RemoveAdsPlan.MONTHLY -> {
                productDetails = cachedSubProductDetails
                offerToken = cachedSubOfferToken
                requiresOfferToken = true
            }

            RemoveAdsPlan.LIFETIME -> {
                productDetails = cachedLifetimeProductDetails
                offerToken = cachedLifetimeOfferToken
                requiresOfferToken = false
            }
        }

        if (productDetails == null || (requiresOfferToken && offerToken.isNullOrEmpty())) {
            _uiState.update {
                it.copy(
                    statusMessage = if (billingClient.isReady) {
                        BillingMessage.PRODUCT_UNAVAILABLE
                    } else {
                        BillingMessage.BILLING_UNAVAILABLE
                    }
                )
            }
            if (billingClient.isReady) {
                queryAllProductDetails()
            } else {
                start()
            }
            return
        }

        val productDetailsParamsBuilder = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(productDetails)
        if (!offerToken.isNullOrEmpty()) {
            productDetailsParamsBuilder.setOfferToken(offerToken)
        }

        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productDetailsParamsBuilder.build()))
            .build()

        _uiState.update { it.copy(purchasingPlan = plan, statusMessage = null) }
        val result = billingClient.launchBillingFlow(activity, flowParams)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            _uiState.update {
                it.copy(
                    purchasingPlan = null,
                    statusMessage = mapErrorToMessage(result.responseCode)
                )
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }

    fun destroy() {
        billingClient.endConnection()
    }

    override fun onPurchasesUpdated(
        billingResult: BillingResult,
        purchases: MutableList<Purchase>?
    ) {
        when (billingResult.responseCode) {
            BillingClient.BillingResponseCode.OK -> {
                val purchaseList = purchases.orEmpty()
                val subEval = RemoveAdsEntitlementEvaluator.evaluate(
                    purchaseList,
                    setOf(REMOVE_ADS_SUBSCRIPTION_ID)
                )
                val lifetimeEval = RemoveAdsEntitlementEvaluator.evaluate(
                    purchaseList,
                    setOf(REMOVE_ADS_LIFETIME_PRODUCT_ID)
                )

                acknowledgeAll(subEval.unacknowledgedTokens + lifetimeEval.unacknowledgedTokens)

                val anyPurchased = subEval.isPurchased || lifetimeEval.isPurchased
                val anyPending = (subEval.isPending || lifetimeEval.isPending) && !anyPurchased

                when {
                    anyPurchased -> {
                        if (subEval.isPurchased) setSubscriptionActive(true)
                        if (lifetimeEval.isPurchased) setLifetimeActive(true)
                        _uiState.update {
                            it.copy(
                                hasActiveSubscription = it.hasActiveSubscription || subEval.isPurchased,
                                hasLifetimePurchase = it.hasLifetimePurchase || lifetimeEval.isPurchased,
                                purchasingPlan = null,
                                isPendingPurchase = false,
                                statusMessage = BillingMessage.PURCHASE_SUCCESS
                            )
                        }
                    }

                    anyPending -> {
                        _uiState.update {
                            it.copy(
                                purchasingPlan = null,
                                isPendingPurchase = true,
                                statusMessage = BillingMessage.PURCHASE_PENDING
                            )
                        }
                    }

                    else -> {
                        _uiState.update { it.copy(purchasingPlan = null) }
                    }
                }
            }

            BillingClient.BillingResponseCode.USER_CANCELED -> {
                _uiState.update { it.copy(purchasingPlan = null) }
            }

            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                _uiState.update { it.copy(purchasingPlan = null) }
                queryExistingPurchases(showRestoreFeedback = true)
            }

            else -> {
                _uiState.update {
                    it.copy(
                        purchasingPlan = null,
                        statusMessage = mapErrorToMessage(billingResult.responseCode)
                    )
                }
            }
        }
    }

    private fun queryAllProductDetails() {
        val remaining = AtomicInteger(2)
        _uiState.update { it.copy(isLoadingProduct = true) }

        fun onOneQueryFinished() {
            if (remaining.decrementAndGet() == 0) {
                _uiState.update { it.copy(isLoadingProduct = false) }
            }
        }

        // 1. Monthly subscription product details
        val subProduct = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(REMOVE_ADS_SUBSCRIPTION_ID)
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        val subParams = QueryProductDetailsParams.newBuilder()
            .setProductList(listOf(subProduct))
            .build()

        billingClient.queryProductDetailsAsync(subParams) { billingResult, queryProductDetailsResult ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                val details = queryProductDetailsResult.productDetailsList.firstOrNull {
                    it.productId == REMOVE_ADS_SUBSCRIPTION_ID
                }
                val selectedOffer = details?.subscriptionOfferDetails?.let { offers ->
                    offers.firstOrNull { it.basePlanId == REMOVE_ADS_MONTHLY_BASE_PLAN_ID }
                        ?: offers.firstOrNull()
                }

                cachedSubProductDetails = details
                cachedSubOfferToken = selectedOffer?.offerToken

                val pricingPhases = selectedOffer?.pricingPhases?.pricingPhaseList.orEmpty()
                val price = pricingPhases.lastOrNull { it.priceAmountMicros > 0L }?.formattedPrice
                    ?: pricingPhases.lastOrNull()?.formattedPrice

                _uiState.update { it.copy(formattedMonthlyPrice = price) }
            }
            onOneQueryFinished()
        }

        // 2. Lifetime one-time product details
        val lifetimeProduct = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(REMOVE_ADS_LIFETIME_PRODUCT_ID)
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        val lifetimeParams = QueryProductDetailsParams.newBuilder()
            .setProductList(listOf(lifetimeProduct))
            .build()

        billingClient.queryProductDetailsAsync(lifetimeParams) { billingResult, queryProductDetailsResult ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                val details = queryProductDetailsResult.productDetailsList.firstOrNull {
                    it.productId == REMOVE_ADS_LIFETIME_PRODUCT_ID
                }
                val offer = details?.oneTimePurchaseOfferDetailsList?.firstOrNull()
                    ?: details?.oneTimePurchaseOfferDetails

                cachedLifetimeProductDetails = details
                cachedLifetimeOfferToken = offer?.offerToken

                _uiState.update { it.copy(formattedLifetimePrice = offer?.formattedPrice) }
            }
            onOneQueryFinished()
        }
    }

    private fun queryExistingPurchases(showRestoreFeedback: Boolean) {
        val remaining = AtomicInteger(2)
        val subResultRef = AtomicReference<PurchaseEntitlementResult?>(null)
        val lifetimeResultRef = AtomicReference<PurchaseEntitlementResult?>(null)
        val errorCodeRef = AtomicInteger(Int.MIN_VALUE)
        val anyOk = AtomicBoolean(false)

        fun finalizeIfReady() {
            if (remaining.decrementAndGet() != 0) return

            if (!anyOk.get()) {
                val errorCode = errorCodeRef.get()
                _uiState.update {
                    it.copy(
                        isRestoring = false,
                        statusMessage = if (showRestoreFeedback && errorCode != Int.MIN_VALUE) {
                            mapErrorToMessage(errorCode)
                        } else {
                            it.statusMessage
                        }
                    )
                }
                return
            }

            val subEval = subResultRef.get()
            val lifetimeEval = lifetimeResultRef.get()

            val tokensToAck = buildList {
                subEval?.let { addAll(it.unacknowledgedTokens) }
                lifetimeEval?.let { addAll(it.unacknowledgedTokens) }
            }
            acknowledgeAll(tokensToAck)

            if (subEval != null) {
                setSubscriptionActive(subEval.isPurchased)
            }
            if (lifetimeEval != null) {
                setLifetimeActive(lifetimeEval.isPurchased)
            }

            _uiState.update { current ->
                val activeSub = subEval?.isPurchased ?: current.hasActiveSubscription
                val activeLifetime = lifetimeEval?.isPurchased ?: current.hasLifetimePurchase
                val anyOwned = activeSub || activeLifetime
                val anyPending = !anyOwned &&
                    ((subEval?.isPending == true) || (lifetimeEval?.isPending == true))

                val message = when {
                    anyOwned && showRestoreFeedback -> BillingMessage.RESTORE_SUCCESS
                    anyPending && showRestoreFeedback -> BillingMessage.PURCHASE_PENDING
                    !anyOwned && showRestoreFeedback -> BillingMessage.RESTORE_NOT_FOUND
                    else -> current.statusMessage
                }

                current.copy(
                    hasActiveSubscription = activeSub,
                    hasLifetimePurchase = activeLifetime,
                    isPendingPurchase = anyPending,
                    isRestoring = false,
                    statusMessage = message
                )
            }
        }

        val subsParams = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()
        billingClient.queryPurchasesAsync(subsParams) { billingResult, purchases ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                anyOk.set(true)
                subResultRef.set(
                    RemoveAdsEntitlementEvaluator.evaluate(
                        purchases,
                        setOf(REMOVE_ADS_SUBSCRIPTION_ID)
                    )
                )
            } else {
                errorCodeRef.compareAndSet(Int.MIN_VALUE, billingResult.responseCode)
            }
            finalizeIfReady()
        }

        val inAppParams = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.INAPP)
            .build()
        billingClient.queryPurchasesAsync(inAppParams) { billingResult, purchases ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                anyOk.set(true)
                lifetimeResultRef.set(
                    RemoveAdsEntitlementEvaluator.evaluate(
                        purchases,
                        setOf(REMOVE_ADS_LIFETIME_PRODUCT_ID)
                    )
                )
            } else {
                errorCodeRef.compareAndSet(Int.MIN_VALUE, billingResult.responseCode)
            }
            finalizeIfReady()
        }
    }

    private fun acknowledgeAll(tokens: List<String>) {
        for (token in tokens) {
            val acknowledgeParams = AcknowledgePurchaseParams.newBuilder()
                .setPurchaseToken(token)
                .build()
            billingClient.acknowledgePurchase(acknowledgeParams) { _ ->
                // Play Store retries unacknowledged queries on next launch/resume if transient.
            }
        }
    }

    private fun setSubscriptionActive(active: Boolean) {
        prefs.edit { putBoolean(KEY_SUBSCRIPTION_ACTIVE, active) }
    }

    private fun setLifetimeActive(active: Boolean) {
        prefs.edit { putBoolean(KEY_LIFETIME_ACTIVE, active) }
    }

    private fun mapErrorToMessage(responseCode: Int): BillingMessage {
        return when (responseCode) {
            BillingClient.BillingResponseCode.BILLING_UNAVAILABLE,
            BillingClient.BillingResponseCode.SERVICE_UNAVAILABLE,
            BillingClient.BillingResponseCode.FEATURE_NOT_SUPPORTED -> {
                BillingMessage.BILLING_UNAVAILABLE
            }

            BillingClient.BillingResponseCode.ITEM_UNAVAILABLE -> {
                BillingMessage.PRODUCT_UNAVAILABLE
            }

            else -> BillingMessage.PURCHASE_ERROR
        }
    }

    companion object {
        /**
         * Subscription ID configured in Google Play Console under
         * Monetize -> Products -> Subscriptions (R$ 9,99 / month).
         */
        const val REMOVE_ADS_SUBSCRIPTION_ID = "remove_ads_monthly"

        /**
         * Base plan ID inside [REMOVE_ADS_SUBSCRIPTION_ID] in Google Play Console.
         */
        const val REMOVE_ADS_MONTHLY_BASE_PLAN_ID = "monthly"

        /**
         * One-time product ID configured in Google Play Console under
         * Monetize -> Products -> One-time products (R$ 100,00 lifetime).
         */
        const val REMOVE_ADS_LIFETIME_PRODUCT_ID = "remove_ads_lifetime"

        val ENTITLEMENT_PRODUCT_IDS: Set<String> = setOf(
            REMOVE_ADS_SUBSCRIPTION_ID,
            REMOVE_ADS_LIFETIME_PRODUCT_ID
        )

        private const val PREFS_NAME = "cetap_billing_prefs"
        private const val KEY_SUBSCRIPTION_ACTIVE = "subscription_active"
        private const val KEY_LIFETIME_ACTIVE = "lifetime_active"
    }
}
