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

enum class BillingMessage {
    PURCHASE_SUCCESS,
    PURCHASE_PENDING,
    RESTORE_SUCCESS,
    RESTORE_NOT_FOUND,
    PRODUCT_UNAVAILABLE,
    BILLING_UNAVAILABLE,
    PURCHASE_ERROR,
    ADMIN_UNLOCK_SUCCESS,
    ADMIN_UNLOCK_INVALID_CODE,
    ADMIN_UNLOCK_NOT_CONFIGURED,
    ADMIN_UNLOCK_REVOKED
}

data class BillingUiState(
    val hasActiveSubscription: Boolean = false,
    val isAdminUnlocked: Boolean = false,
    val formattedPrice: String? = null,
    val isLoadingProduct: Boolean = false,
    val isPurchasing: Boolean = false,
    val isRestoring: Boolean = false,
    val isPendingPurchase: Boolean = false,
    val isAdminUnlockConfigured: Boolean = AdminUnlockVerifier.isConfigured(),
    val statusMessage: BillingMessage? = null
) {
    val adsRemoved: Boolean
        get() = hasActiveSubscription || isAdminUnlocked
}

/**
 * Pure resolution result derived from Google Play subscription records for
 * [RemoveAdsBillingManager.REMOVE_ADS_SUBSCRIPTION_ID].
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
        productId: String = RemoveAdsBillingManager.REMOVE_ADS_SUBSCRIPTION_ID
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
        return evaluateSnapshots(snapshots, productId)
    }

    fun evaluateSnapshots(
        snapshots: List<PurchaseSnapshot>,
        productId: String = RemoveAdsBillingManager.REMOVE_ADS_SUBSCRIPTION_ID
    ): PurchaseEntitlementResult {
        val matchingPurchases = snapshots.filter { snapshot ->
            productId in snapshot.productIds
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
 * Manages the monthly "Remove Ads" Google Play subscription (R$ 10,00/month configured
 * in Play Console), automatic acknowledgment, subscription restoration, and an
 * independent admin-only manual free unlock.
 */
class RemoveAdsBillingManager(context: Context) : PurchasesUpdatedListener {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _uiState = MutableStateFlow(
        BillingUiState(
            hasActiveSubscription = prefs.getBoolean(KEY_SUBSCRIPTION_ACTIVE, false),
            isAdminUnlocked = prefs.getBoolean(KEY_ADMIN_UNLOCKED, false),
            isAdminUnlockConfigured = AdminUnlockVerifier.isConfigured()
        )
    )
    val uiState: StateFlow<BillingUiState> = _uiState.asStateFlow()

    @Volatile
    private var cachedProductDetails: ProductDetails? = null

    @Volatile
    private var cachedOfferToken: String? = null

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
            queryProductDetails()
            queryExistingSubscriptions(showRestoreFeedback = false)
            return
        }

        _uiState.update { it.copy(isLoadingProduct = true) }
        billingClient.startConnection(
            object : BillingClientStateListener {
                override fun onBillingSetupFinished(billingResult: BillingResult) {
                    if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                        queryProductDetails()
                        queryExistingSubscriptions(showRestoreFeedback = false)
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
            queryExistingSubscriptions(showRestoreFeedback = false)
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
        queryExistingSubscriptions(showRestoreFeedback = true)
    }

    fun launchPurchaseFlow(activity: Activity) {
        val productDetails = cachedProductDetails
        val offerToken = cachedOfferToken
        if (productDetails == null || offerToken.isNullOrEmpty()) {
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
                queryProductDetails()
            } else {
                start()
            }
            return
        }

        val productDetailsParams = BillingFlowParams.ProductDetailsParams.newBuilder()
            .setProductDetails(productDetails)
            .setOfferToken(offerToken)
            .build()

        val flowParams = BillingFlowParams.newBuilder()
            .setProductDetailsParamsList(listOf(productDetailsParams))
            .build()

        _uiState.update { it.copy(isPurchasing = true, statusMessage = null) }
        val result = billingClient.launchBillingFlow(activity, flowParams)
        if (result.responseCode != BillingClient.BillingResponseCode.OK) {
            _uiState.update {
                it.copy(
                    isPurchasing = false,
                    statusMessage = mapErrorToMessage(result.responseCode)
                )
            }
        }
    }

    fun unlockAsAdmin(code: String): Boolean {
        if (!AdminUnlockVerifier.isConfigured()) {
            _uiState.update {
                it.copy(statusMessage = BillingMessage.ADMIN_UNLOCK_NOT_CONFIGURED)
            }
            return false
        }

        if (!AdminUnlockVerifier.verify(code)) {
            _uiState.update {
                it.copy(statusMessage = BillingMessage.ADMIN_UNLOCK_INVALID_CODE)
            }
            return false
        }

        setAdminUnlocked(true)
        _uiState.update {
            it.copy(
                isAdminUnlocked = true,
                statusMessage = BillingMessage.ADMIN_UNLOCK_SUCCESS
            )
        }
        return true
    }

    fun revokeAdminUnlock() {
        setAdminUnlocked(false)
        _uiState.update {
            it.copy(
                isAdminUnlocked = false,
                statusMessage = BillingMessage.ADMIN_UNLOCK_REVOKED
            )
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
                val evaluation = RemoveAdsEntitlementEvaluator.evaluate(purchases.orEmpty())
                acknowledgeAll(evaluation.unacknowledgedTokens)

                when {
                    evaluation.isPurchased -> {
                        setSubscriptionActive(true)
                        _uiState.update {
                            it.copy(
                                hasActiveSubscription = true,
                                isPurchasing = false,
                                isPendingPurchase = false,
                                statusMessage = BillingMessage.PURCHASE_SUCCESS
                            )
                        }
                    }

                    evaluation.isPending -> {
                        _uiState.update {
                            it.copy(
                                isPurchasing = false,
                                isPendingPurchase = true,
                                statusMessage = BillingMessage.PURCHASE_PENDING
                            )
                        }
                    }

                    else -> {
                        _uiState.update { it.copy(isPurchasing = false) }
                    }
                }
            }

            BillingClient.BillingResponseCode.USER_CANCELED -> {
                _uiState.update { it.copy(isPurchasing = false) }
            }

            BillingClient.BillingResponseCode.ITEM_ALREADY_OWNED -> {
                _uiState.update { it.copy(isPurchasing = false) }
                queryExistingSubscriptions(showRestoreFeedback = true)
            }

            else -> {
                _uiState.update {
                    it.copy(
                        isPurchasing = false,
                        statusMessage = mapErrorToMessage(billingResult.responseCode)
                    )
                }
            }
        }
    }

    private fun queryProductDetails() {
        val product = QueryProductDetailsParams.Product.newBuilder()
            .setProductId(REMOVE_ADS_SUBSCRIPTION_ID)
            .setProductType(BillingClient.ProductType.SUBS)
            .build()

        val params = QueryProductDetailsParams.newBuilder()
            .setProductList(listOf(product))
            .build()

        _uiState.update { it.copy(isLoadingProduct = true) }
        billingClient.queryProductDetailsAsync(params) { billingResult, queryProductDetailsResult ->
            if (billingResult.responseCode == BillingClient.BillingResponseCode.OK) {
                val details = queryProductDetailsResult.productDetailsList.firstOrNull {
                    it.productId == REMOVE_ADS_SUBSCRIPTION_ID
                }
                val selectedOffer = details?.subscriptionOfferDetails?.let { offers ->
                    offers.firstOrNull { it.basePlanId == REMOVE_ADS_MONTHLY_BASE_PLAN_ID }
                        ?: offers.firstOrNull()
                }

                cachedProductDetails = details
                cachedOfferToken = selectedOffer?.offerToken

                val pricingPhases = selectedOffer?.pricingPhases?.pricingPhaseList.orEmpty()
                val price = pricingPhases.lastOrNull { it.priceAmountMicros > 0L }?.formattedPrice
                    ?: pricingPhases.lastOrNull()?.formattedPrice

                _uiState.update {
                    it.copy(
                        formattedPrice = price,
                        isLoadingProduct = false
                    )
                }
            } else {
                _uiState.update { it.copy(isLoadingProduct = false) }
            }
        }
    }

    private fun queryExistingSubscriptions(showRestoreFeedback: Boolean) {
        val params = QueryPurchasesParams.newBuilder()
            .setProductType(BillingClient.ProductType.SUBS)
            .build()

        billingClient.queryPurchasesAsync(params) { billingResult, purchases ->
            if (billingResult.responseCode != BillingClient.BillingResponseCode.OK) {
                _uiState.update {
                    it.copy(
                        isRestoring = false,
                        statusMessage = if (showRestoreFeedback) {
                            mapErrorToMessage(billingResult.responseCode)
                        } else {
                            it.statusMessage
                        }
                    )
                }
                return@queryPurchasesAsync
            }

            val evaluation = RemoveAdsEntitlementEvaluator.evaluate(purchases)
            acknowledgeAll(evaluation.unacknowledgedTokens)
            setSubscriptionActive(evaluation.isPurchased)

            _uiState.update { current ->
                val message = when {
                    evaluation.isPurchased && showRestoreFeedback -> BillingMessage.RESTORE_SUCCESS
                    evaluation.isPending && showRestoreFeedback -> BillingMessage.PURCHASE_PENDING
                    !evaluation.isPurchased && showRestoreFeedback -> BillingMessage.RESTORE_NOT_FOUND
                    else -> current.statusMessage
                }
                current.copy(
                    hasActiveSubscription = evaluation.isPurchased,
                    isPendingPurchase = evaluation.isPending,
                    isRestoring = false,
                    statusMessage = message
                )
            }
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

    private fun setAdminUnlocked(unlocked: Boolean) {
        prefs.edit { putBoolean(KEY_ADMIN_UNLOCKED, unlocked) }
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
         * Monetize -> Products -> Subscriptions (R$ 10,00 / month).
         */
        const val REMOVE_ADS_SUBSCRIPTION_ID = "remove_ads_monthly"

        /**
         * Base plan ID inside [REMOVE_ADS_SUBSCRIPTION_ID] in Google Play Console.
         */
        const val REMOVE_ADS_MONTHLY_BASE_PLAN_ID = "monthly"

        private const val PREFS_NAME = "cetap_billing_prefs"
        private const val KEY_SUBSCRIPTION_ACTIVE = "subscription_active"
        private const val KEY_ADMIN_UNLOCKED = "admin_unlocked"
    }
}
