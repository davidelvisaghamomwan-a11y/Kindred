package com.example.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.model.GiftWalletUiState

@Composable
fun GiftBalanceCard(wallet: GiftWalletUiState, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        onClick = onClick
    ) {
        Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("🎁 Gift balance", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                Text("View wallet", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
            }
            Text(text = "${wallet.giftBalance} coins", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Text(
                text = "Withdrawals coming soon • ${wallet.pendingWithdrawalBalance} pending",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
fun GiftSendDialog(
    recipientName: String,
    availableCoins: Long,
    isSending: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onSend: (Long, String) -> Unit
) {
    var amountText by remember { mutableStateOf("10") }
    var message by remember { mutableStateOf("") }
    val amount = amountText.toLongOrNull()
    val canSend = amount != null && amount in 1L..100_000L && amount <= availableCoins && !isSending
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("🎁 Send a gift") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Send coins to $recipientName.")
                Text("Your available coins: $availableCoins", style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf(10, 25, 50, 100).forEach { coins ->
                        OutlinedButton(
                            onClick = { amountText = coins.toString() },
                            contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 9.dp, vertical = 4.dp)
                        ) { Text("$coins") }
                    }
                }
                OutlinedTextField(
                    value = amountText,
                    onValueChange = { amountText = it.filter(Char::isDigit).take(6) },
                    label = { Text("Coins to gift") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = message,
                    onValueChange = { message = it.take(140) },
                    label = { Text("Add a message (optional)") },
                    supportingText = { Text("${message.length}/140") },
                    modifier = Modifier.fillMaxWidth(),
                    minLines = 2,
                    maxLines = 3
                )
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (amount != null && amount > availableCoins) {
                    Text("You don't have enough coins.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                }
                Text(
                    "Coin purchases are not available yet. You can only gift coins already in your wallet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(onClick = { amount?.let { onSend(it, message.trim()) } }, enabled = canSend) {
                Text(if (isSending) "Sending…" else "Send gift")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !isSending) { Text("Cancel") } }
    )
}

@Composable
fun GiftWalletDialog(
    wallet: GiftWalletUiState,
    onDismiss: () -> Unit,
    onRequestWithdrawal: (Long) -> Unit,
    onRefresh: () -> Unit
) {
    var amountText by remember { mutableStateOf("") }
    var showWithdrawalForm by remember { mutableStateOf(false) }
    val amount = amountText.toLongOrNull()
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("🎁 Your Gift Wallet") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Spendable coins"); Text("${wallet.coinBalance}", fontWeight = FontWeight.SemiBold)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Gift earnings"); Text("${wallet.giftBalance}", fontWeight = FontWeight.SemiBold)
                }
                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Pending withdrawal"); Text("${wallet.pendingWithdrawalBalance}", fontWeight = FontWeight.SemiBold)
                }
                Text(
                    "Gift earnings are separate from coins you can spend. Withdrawals are not available yet; future requests will require identity verification and moderator review. No cash payouts are currently sent.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                OutlinedButton(onClick = onRefresh, enabled = !wallet.isLoading) {
                    Text(if (wallet.isLoading) "Refreshing…" else "Refresh wallet")
                }
                if (wallet.error != null) Text(wallet.error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                if (wallet.transactions.isNotEmpty()) {
                    Text("Recent activity", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    wallet.transactions.take(5).forEach { item ->
                        val label = when (item.entryType) {
                            "GIFT_SENT" -> "Gift sent"
                            "GIFT_RECEIVED" -> "Gift received"
                            "WITHDRAWAL_REQUESTED" -> "Withdrawal requested"
                            else -> item.entryType.replace('_', ' ').lowercase().replaceFirstChar(Char::uppercase)
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(label, style = MaterialTheme.typography.bodySmall)
                            Text(
                                if (item.coinDelta != 0L) "${item.coinDelta} coins" else "${item.giftDelta} gift coins",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold
                            )
                        }
                        if (item.message.isNotBlank()) Text(item.message, style = MaterialTheme.typography.labelSmall)
                    }
                }
                if (wallet.withdrawals.isNotEmpty()) {
                    Text("Withdrawal requests", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    wallet.withdrawals.take(5).forEach { withdrawal ->
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text("${withdrawal.amountCoins} coins", style = MaterialTheme.typography.bodySmall)
                            Text(
                                withdrawal.status.replace('_', ' ').lowercase().replaceFirstChar(Char::uppercase),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
                if (wallet.withdrawalsEnabled) {
                    if (showWithdrawalForm) {
                        OutlinedTextField(
                            value = amountText,
                            onValueChange = { amountText = it.filter(Char::isDigit).take(7) },
                            label = { Text("Gift coins to request") },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Button(
                            onClick = { amount?.let(onRequestWithdrawal) },
                            enabled = amount != null && amount in 1L..wallet.giftBalance
                        ) { Text("Submit for review") }
                    } else {
                        OutlinedButton(onClick = { showWithdrawalForm = true }, enabled = wallet.giftBalance > 0L) {
                            Text("Request withdrawal")
                        }
                    }
                } else {
                    Text(
                        "Withdrawals are coming soon. Kindred will enable requests after payout setup and secure moderator review are ready.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text("Buy coins: coming soon", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } }
    )
}
