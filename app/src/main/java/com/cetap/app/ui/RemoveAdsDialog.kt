package com.cetap.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.cetap.app.R
import com.cetap.app.billing.BillingMessage
import com.cetap.app.billing.BillingUiState
import com.cetap.app.ui.theme.AppAccent
import com.cetap.app.ui.theme.AppBackground
import com.cetap.app.ui.theme.AppMutedText
import com.cetap.app.ui.theme.AppOnBackground
import com.cetap.app.ui.theme.AppSurface

private const val ADMIN_UNLOCK_TAP_THRESHOLD = 5

@Composable
fun RemoveAdsDialog(
    billingState: BillingUiState,
    startWithAdminPanelOpen: Boolean = false,
    onPurchaseClick: () -> Unit,
    onRestoreClick: () -> Unit,
    onAdminUnlock: (String) -> Boolean,
    onAdminRevoke: () -> Unit,
    onDismiss: () -> Unit
) {
    var titleTapCount by remember { mutableIntStateOf(0) }
    var showAdminPanel by remember(startWithAdminPanelOpen, billingState.isAdminUnlocked) {
        mutableStateOf(startWithAdminPanelOpen || billingState.isAdminUnlocked)
    }
    var adminCode by remember { mutableStateOf("") }
    val uriHandler = LocalUriHandler.current
    val privacyPolicyUrl = stringResource(R.string.privacy_policy_url)

    val isBusy = billingState.isPurchasing || billingState.isRestoring
    val buyButtonLabel = when {
        billingState.isLoadingProduct -> stringResource(R.string.billing_loading)
        billingState.formattedPrice != null -> stringResource(
            R.string.remove_ads_buy_with_price,
            billingState.formattedPrice
        )
        else -> stringResource(R.string.remove_ads_buy_default)
    }

    AlertDialog(
        onDismissRequest = { if (!isBusy) onDismiss() },
        containerColor = AppSurface,
        titleContentColor = AppOnBackground,
        textContentColor = AppMutedText,
        shape = RoundedCornerShape(24.dp),
        title = {
            Text(
                text = stringResource(R.string.remove_ads_dialog_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                modifier = Modifier.clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null
                ) {
                    titleTapCount += 1
                    if (titleTapCount >= ADMIN_UNLOCK_TAP_THRESHOLD) {
                        showAdminPanel = !showAdminPanel
                        titleTapCount = 0
                    }
                }
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(
                        text = stringResource(R.string.remove_ads_dialog_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppMutedText
                    )

                    TextButton(
                        onClick = { runCatching { uriHandler.openUri(privacyPolicyUrl) } },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = stringResource(R.string.privacy_policy_label),
                            style = MaterialTheme.typography.labelMedium,
                            color = AppAccent
                        )
                    }

                val messageText = billingState.statusMessage?.let { billingMessageText(it) }
                    ?: if (billingState.isPendingPurchase) {
                        stringResource(R.string.billing_purchase_pending)
                    } else {
                        null
                    }

                if (messageText != null) {
                    val isPositive =
                        billingState.statusMessage == BillingMessage.PURCHASE_SUCCESS ||
                            billingState.statusMessage == BillingMessage.RESTORE_SUCCESS ||
                            billingState.statusMessage == BillingMessage.ADMIN_UNLOCK_SUCCESS
                    val isError =
                        billingState.statusMessage == BillingMessage.ADMIN_UNLOCK_INVALID_CODE ||
                            billingState.statusMessage == BillingMessage.PURCHASE_ERROR ||
                            billingState.statusMessage == BillingMessage.ADMIN_UNLOCK_NOT_CONFIGURED
                    val messageColor = when {
                        isPositive -> Color(0xFF4ADE80)
                        isError -> Color(0xFFF87171)
                        else -> AppAccent
                    }
                    Text(
                        text = messageText,
                        style = MaterialTheme.typography.bodySmall.copy(
                            fontWeight = FontWeight.Medium
                        ),
                        color = messageColor
                    )
                }

                Spacer(modifier = Modifier.height(4.dp))

                Button(
                    onClick = onPurchaseClick,
                    enabled = !isBusy && !billingState.adsRemoved,
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AppAccent,
                        contentColor = AppBackground
                    ),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    if (billingState.isPurchasing) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = AppBackground
                        )
                    } else {
                        Text(
                            text = buyButtonLabel,
                            style = MaterialTheme.typography.labelLarge.copy(
                                fontWeight = FontWeight.Bold
                            )
                        )
                    }
                }

                if (showAdminPanel) {
                    HorizontalDivider(
                        thickness = 1.dp,
                        color = AppMutedText.copy(alpha = 0.2f)
                    )

                    Text(
                        text = stringResource(R.string.admin_section_title),
                        style = MaterialTheme.typography.labelLarge.copy(
                            fontWeight = FontWeight.SemiBold
                        ),
                        color = AppOnBackground
                    )

                    if (billingState.isAdminUnlocked) {
                        Text(
                            text = stringResource(R.string.admin_active_badge),
                            style = MaterialTheme.typography.bodySmall,
                            color = Color(0xFF4ADE80)
                        )
                        OutlinedButton(
                            onClick = onAdminRevoke,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(R.string.admin_revoke_action),
                                color = AppMutedText
                            )
                        }
                    } else {
                        OutlinedTextField(
                            value = adminCode,
                            onValueChange = { adminCode = it },
                            label = { Text(stringResource(R.string.admin_code_label)) },
                            singleLine = true,
                            visualTransformation = PasswordVisualTransformation(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Password,
                                imeAction = ImeAction.Done
                            ),
                            keyboardActions = KeyboardActions(
                                onDone = {
                                    if (onAdminUnlock(adminCode)) {
                                        adminCode = ""
                                    }
                                }
                            ),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedBorderColor = AppAccent,
                                unfocusedBorderColor = AppMutedText.copy(alpha = 0.4f),
                                focusedTextColor = AppOnBackground,
                                unfocusedTextColor = AppOnBackground,
                                focusedLabelColor = AppAccent,
                                unfocusedLabelColor = AppMutedText
                            ),
                            modifier = Modifier.fillMaxWidth()
                        )

                        OutlinedButton(
                            onClick = {
                                if (onAdminUnlock(adminCode)) {
                                    adminCode = ""
                                }
                            },
                            enabled = adminCode.isNotBlank() && !isBusy,
                            shape = RoundedCornerShape(999.dp),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = stringResource(R.string.admin_unlock_action),
                                color = AppAccent,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = FontWeight.SemiBold
                                )
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(
                onClick = onRestoreClick,
                enabled = !isBusy && !billingState.hasActiveSubscription
            ) {
                Text(
                    text = if (billingState.isRestoring) {
                        stringResource(R.string.billing_loading)
                    } else {
                        stringResource(R.string.remove_ads_restore)
                    },
                    color = AppAccent
                )
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isBusy
            ) {
                Text(
                    text = stringResource(R.string.remove_ads_close),
                    color = AppMutedText
                )
            }
        }
    )
}

@Composable
private fun billingMessageText(message: BillingMessage): String {
    return when (message) {
        BillingMessage.PURCHASE_SUCCESS -> stringResource(R.string.billing_purchase_success)
        BillingMessage.PURCHASE_PENDING -> stringResource(R.string.billing_purchase_pending)
        BillingMessage.RESTORE_SUCCESS -> stringResource(R.string.billing_restore_success)
        BillingMessage.RESTORE_NOT_FOUND -> stringResource(R.string.billing_restore_not_found)
        BillingMessage.PRODUCT_UNAVAILABLE -> stringResource(R.string.billing_product_unavailable)
        BillingMessage.BILLING_UNAVAILABLE -> stringResource(R.string.billing_unavailable)
        BillingMessage.PURCHASE_ERROR -> stringResource(R.string.billing_purchase_error)
        BillingMessage.ADMIN_UNLOCK_SUCCESS -> stringResource(R.string.billing_admin_unlock_success)
        BillingMessage.ADMIN_UNLOCK_INVALID_CODE -> stringResource(R.string.billing_admin_invalid_code)
        BillingMessage.ADMIN_UNLOCK_NOT_CONFIGURED -> {
            stringResource(R.string.billing_admin_not_configured)
        }
        BillingMessage.ADMIN_UNLOCK_REVOKED -> stringResource(R.string.billing_admin_revoked)
    }
}
