package com.healthassistant.finance;

import java.util.EnumSet;
import java.util.Set;

enum TransactionSource {
    MBANK_PDF,
    MBANK_CSV,
    MANUAL,
    CASH;

    static final Set<TransactionSource> BANK_EXPORTS = Set.copyOf(EnumSet.of(MBANK_PDF, MBANK_CSV));
}
