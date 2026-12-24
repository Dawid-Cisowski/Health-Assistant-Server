package com.healthassistant.finance;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.function.LongPredicate;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.LongStream;
import java.util.stream.Stream;

/**
 * Finds monthly payments. Payments to one merchant form a series when they come about once a month; when the
 * merchant is also paid at other times (e.g. a shop that sells a subscription), only identical amounts repeated
 * every month count.
 */
final class RecurringPaymentDetector {

    private static final int MIN_PAYMENTS = 3;
    private static final int MIN_GAP_BETWEEN_CYCLES = 20;
    private static final int GRACE_DAYS = 7;
    private static final int LONGEST_MONTH = 31;
    private static final int HALF_MONTH = 15;
    private static final BigDecimal MAX_AMOUNT_RATIO = BigDecimal.valueOf(3);
    private static final Pattern VARIABLE_PARTS = Pattern.compile("\\S*\\d\\S*|[^\\p{L}\\s]+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");

    private RecurringPaymentDetector() {
    }

    /** dataThrough is the last day covered by the data; a payment due later than that is not missing yet. */
    static List<RecurringPayment> detect(Collection<Payment> payments, LocalDate dataThrough) {
        return payments.stream()
                .collect(Collectors.groupingBy(payment -> merchantOf(payment.description())))
                .values().stream()
                .flatMap(RecurringPaymentDetector::monthlySeries)
                .map(series -> describe(series, dataThrough))
                .sorted(Comparator.comparing(RecurringPayment::status)
                        .thenComparing(RecurringPayment::nextPaymentDate)
                        .thenComparing(RecurringPayment::name))
                .toList();
    }

    private static Stream<List<Payment>> monthlySeries(List<Payment> merchantPayments) {
        var sorted = merchantPayments.stream().sorted(Comparator.comparing(Payment::date)).toList();
        if (isMonthlyMerchant(sorted)) {
            return Stream.of(sorted);
        }
        return sorted.stream()
                .collect(Collectors.groupingBy(Payment::amount))
                .values().stream()
                .filter(sameAmount -> sameAmount.size() >= MIN_PAYMENTS
                        && gaps(sameAmount).allMatch(gap -> gap >= 26 && gap <= 35));
    }

    /** Tolerates varying bills and a skipped month, but not extra payments in between. */
    private static boolean isMonthlyMerchant(List<Payment> sorted) {
        if (sorted.size() < MIN_PAYMENTS || gaps(sorted).anyMatch(gap -> gap < MIN_GAP_BETWEEN_CYCLES)) {
            return false;
        }
        LongPredicate monthly = gap -> gap >= 24 && gap <= 38;
        var monthlyGaps = gaps(sorted).filter(monthly).count();
        var amounts = sorted.stream().map(Payment::amount).sorted().toList();
        return monthlyGaps * 3 >= (sorted.size() - 1) * 2L
                && amounts.getLast().compareTo(amounts.getFirst().multiply(MAX_AMOUNT_RATIO)) <= 0;
    }

    private static LongStream gaps(List<Payment> sorted) {
        return IntStream.range(1, sorted.size())
                .mapToLong(index -> ChronoUnit.DAYS.between(sorted.get(index - 1).date(), sorted.get(index).date()));
    }

    private static RecurringPayment describe(List<Payment> series, LocalDate dataThrough) {
        var last = series.getLast();
        var typicalDay = typicalDay(series);
        var expected = nextAfter(last.date(), typicalDay);
        var missed = expected.plusDays(GRACE_DAYS).isBefore(dataThrough);
        var next = missed
                ? Stream.iterate(expected, date -> nextAfter(date, typicalDay))
                        .filter(date -> date.isAfter(dataThrough)).findFirst().orElseThrow()
                : expected;
        var amountVaries = series.stream().map(Payment::amount).distinct().count() > 1;
        return new RecurringPayment(last.description(), last.category(), last.amount(), amountVaries,
                Money.median(series.stream().map(Payment::amount)), typicalDay, series.size(), last.date(), next,
                missed ? Status.UNCERTAIN : Status.ACTIVE);
    }

    /** Median day; payments around the turn of the month (30, 31, 1, 2) are treated as neighbours. */
    private static int typicalDay(List<Payment> series) {
        var days = series.stream().mapToInt(payment -> payment.date().getDayOfMonth()).toArray();
        var spread = IntStream.of(days).summaryStatistics();
        var aroundMonthEnd = spread.getMax() - spread.getMin() > HALF_MONTH;
        var sorted = IntStream.of(days)
                .map(day -> aroundMonthEnd && day <= HALF_MONTH ? day + LONGEST_MONTH : day)
                .sorted()
                .toArray();
        var median = sorted[(sorted.length - 1) / 2];
        return median > LONGEST_MONTH ? median - LONGEST_MONTH : median;
    }

    private static LocalDate nextAfter(LocalDate last, int typicalDay) {
        var monthLater = last.plusMonths(1);
        return Stream.of(-1, 0, 1)
                .map(offset -> onDay(YearMonth.from(monthLater).plusMonths(offset), typicalDay))
                .min(Comparator.comparingLong(date -> Math.abs(ChronoUnit.DAYS.between(date, monthLater))))
                .orElseThrow();
    }

    private static LocalDate onDay(YearMonth month, int day) {
        return month.atDay(Math.min(day, month.lengthOfMonth()));
    }

    /** Invoice numbers, dates and punctuation change every month, the merchant name does not. */
    private static String merchantOf(String description) {
        var normalized = FinanceText.normalize(description);
        var stable = WHITESPACE.matcher(VARIABLE_PARTS.matcher(normalized).replaceAll(" ")).replaceAll(" ").strip();
        return stable.isEmpty() ? normalized : stable;
    }

    enum Status {
        ACTIVE,
        UNCERTAIN
    }

    record Payment(LocalDate date, BigDecimal amount, String description, TransactionCategory category) {
    }

    record RecurringPayment(String name, TransactionCategory category, BigDecimal amount, boolean amountVaries,
                            BigDecimal medianAmount, int typicalDayOfMonth, int paymentCount,
                            LocalDate lastPaymentDate, LocalDate nextPaymentDate, Status status) {
    }
}
