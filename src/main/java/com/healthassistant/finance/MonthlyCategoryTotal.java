package com.healthassistant.finance;

import java.math.BigDecimal;
import java.time.YearMonth;

record MonthlyCategoryTotal(YearMonth month, TransactionCategory category, BigDecimal total) {

    /** Used by the JPQL constructor expression. */
    MonthlyCategoryTotal(Integer year, Integer month, TransactionCategory category, BigDecimal total) {
        this(YearMonth.of(year, month), category, total);
    }
}
