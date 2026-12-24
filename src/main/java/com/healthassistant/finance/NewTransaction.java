package com.healthassistant.finance;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.regex.Pattern;

/** Validated transaction, ready to be stored. */
record NewTransaction(LocalDate date, BigDecimal amount, TransactionKind kind, TransactionCategory category,
                      String description, Long accountId, TransactionSource source, String idempotencyKey) {

    private static final Pattern ATM_WITHDRAWAL =
            Pattern.compile("BANKOMA[TC]|WYPLATA GOTOWKI|PLANET CASH|(?:ATM|CASH) WITHDRAWAL");
    /** Cash deposits and ATM fees mention the ATM too, but no cash is handed out. */
    private static final Pattern NOT_A_WITHDRAWAL = Pattern.compile("OPLATA|PROWIZJA|WPLATA|\\bFEE\\b");

    boolean isAtmWithdrawal() {
        if (kind == TransactionKind.INCOME || source == TransactionSource.CASH) {
            return false;
        }
        var normalized = FinanceText.normalize(description);
        return ATM_WITHDRAWAL.matcher(normalized).find() && !NOT_A_WITHDRAWAL.matcher(normalized).find();
    }
}
