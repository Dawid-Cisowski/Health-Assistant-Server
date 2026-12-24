package com.healthassistant.finance;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.stream.Stream;

record MonthRange(YearMonth from, YearMonth to) {

    private static final int MAX_MONTHS = 120;

    static MonthRange parse(String from, String to) {
        var range = new MonthRange(FinanceInput.month("from", from), FinanceInput.month("to", to));
        if (range.from.isAfter(range.to)) {
            throw new FinanceValidationException("from cannot be after to");
        }
        if (range.length() > MAX_MONTHS) {
            throw new FinanceValidationException("The range is too long, at most " + MAX_MONTHS + " months");
        }
        return range;
    }

    List<YearMonth> months() {
        return Stream.iterate(from, month -> month.plusMonths(1)).limit(length()).toList();
    }

    LocalDate firstDay() {
        return from.atDay(1);
    }

    LocalDate lastDay() {
        return to.atEndOfMonth();
    }

    private long length() {
        return ChronoUnit.MONTHS.between(from, to) + 1;
    }
}
