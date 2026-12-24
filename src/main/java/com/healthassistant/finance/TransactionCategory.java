package com.healthassistant.finance;

import java.util.Arrays;
import java.util.List;

enum TransactionCategory {
    FOOD_AND_DRINKS(TransactionKind.EXPENSE),
    TRANSPORT(TransactionKind.EXPENSE),
    SHOPPING(TransactionKind.EXPENSE),
    ENTERTAINMENT(TransactionKind.EXPENSE),
    SUBSCRIPTIONS(TransactionKind.EXPENSE),
    HEALTH(TransactionKind.EXPENSE),
    HOUSING(TransactionKind.EXPENSE),
    UTILITIES(TransactionKind.EXPENSE),
    EDUCATION(TransactionKind.EXPENSE),
    TRAVEL(TransactionKind.EXPENSE),
    BUSINESS(TransactionKind.EXPENSE),
    OTHER(TransactionKind.EXPENSE),
    BUSINESS_INCOME(TransactionKind.INCOME),
    SALARY(TransactionKind.INCOME),
    INTEREST(TransactionKind.INCOME),
    REFUND(TransactionKind.INCOME),
    OTHER_INCOME(TransactionKind.INCOME);

    private final TransactionKind kind;

    TransactionCategory(TransactionKind kind) {
        this.kind = kind;
    }

    TransactionKind kind() {
        return kind;
    }

    boolean isUncategorized() {
        return this == OTHER || this == OTHER_INCOME;
    }

    /** Category of a transaction nobody managed to classify; null for transfers, which have none. */
    static TransactionCategory fallbackFor(TransactionKind kind) {
        return switch (kind) {
            case EXPENSE -> OTHER;
            case INCOME -> OTHER_INCOME;
            case TRANSFER -> null;
        };
    }

    static List<TransactionCategory> of(TransactionKind kind) {
        return Arrays.stream(values()).filter(category -> category.kind == kind).toList();
    }
}
