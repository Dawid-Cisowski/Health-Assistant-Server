package com.healthassistant.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.stream.Stream;

final class Money {

    static final BigDecimal ZERO = new BigDecimal("0.00");

    private static final BigDecimal HUNDRED = BigDecimal.valueOf(100);
    private static final BigDecimal TWO = BigDecimal.valueOf(2);

    private Money() {
    }

    static BigDecimal sum(Stream<BigDecimal> amounts) {
        return amounts.reduce(ZERO, BigDecimal::add);
    }

    /** Percentage with 2 decimals; null when there is nothing to compare with. */
    static BigDecimal percentOf(BigDecimal part, BigDecimal whole) {
        return whole.signum() == 0 ? null
                : part.multiply(HUNDRED).divide(whole.abs(), 2, RoundingMode.HALF_UP);
    }

    static BigDecimal median(Stream<BigDecimal> amounts) {
        List<BigDecimal> sorted = amounts.sorted().toList();
        if (sorted.isEmpty()) {
            return ZERO;
        }
        var upper = sorted.get(sorted.size() / 2);
        var lower = sorted.get((sorted.size() - 1) / 2);
        return lower.add(upper).divide(TWO, 2, RoundingMode.HALF_UP);
    }
}
