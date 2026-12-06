package com.example.model

data class GiftWalletTransaction(
    val id: String = "",
    val entryType: String = "",
    val coinDelta: Long = 0L,
    val giftDelta: Long = 0L,
    val counterpartyUid: String = "",
    val message: String = "",
    val createdAt: String = ""
)

data class GiftWithdrawalRecord(
    val id: String = "",
    val amountCoins: Long = 0L,
    val status: String = "",
    val createdAt: String = ""
)

data class GiftWalletUiState(
    val coinBalance: Long = 0L,
    val giftBalance: Long = 0L,
    val pendingWithdrawalBalance: Long = 0L,
    val transactions: List<GiftWalletTransaction> = emptyList(),
    val withdrawals: List<GiftWithdrawalRecord> = emptyList(),
    val isLoading: Boolean = false,
    val isSending: Boolean = false,
    val error: String? = null,
    val coinPurchasesEnabled: Boolean = false,
    val withdrawalsEnabled: Boolean = false
)
