package com.healthassistant.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;

/**
 * Content-based transaction identity shared by import deduplication and duplicate reporting.
 */
record TransactionContentKey(
        Long accountId,
        LocalDate date,
        BigDecimal amount,
        TransactionKind kind,
        String normalizedDescription
) {

    static TransactionContentKey of(NewTransaction transaction) {
        return new TransactionContentKey(
                transaction.accountId(),
                transaction.date(),
                canonicalAmount(transaction.amount()),
                transaction.kind(),
                FinanceText.normalizeForDeduplication(transaction.description()));
    }

    static TransactionContentKey of(FinanceTransaction transaction) {
        return new TransactionContentKey(
                transaction.getAccountId(),
                transaction.getDate(),
                canonicalAmount(transaction.getAmount()),
                transaction.getKind(),
                FinanceText.normalizeForDeduplication(transaction.getDescription()));
    }

    private static BigDecimal canonicalAmount(BigDecimal amount) {
        return amount.setScale(2, RoundingMode.HALF_UP);
    }
}
