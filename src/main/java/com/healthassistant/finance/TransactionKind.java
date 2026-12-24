package com.healthassistant.finance;

enum TransactionKind {
    EXPENSE,
    INCOME,
    /** Movement between own accounts: neither an expense nor an income, has no category. */
    TRANSFER
}
