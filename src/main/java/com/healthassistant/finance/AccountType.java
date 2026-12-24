package com.healthassistant.finance;

enum AccountType {
    BUSINESS,
    PERSONAL_SPENDING,
    PERSONAL_SAVINGS,
    IKE,
    BROKERAGE,
    CASH,
    OTHER;

    boolean isInvestment() {
        return this == IKE || this == BROKERAGE;
    }
}
