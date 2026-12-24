package com.healthassistant.finance;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@Service
@RequiredArgsConstructor
class CategoryTrendService {

    private final FinanceTransactionRepository transactions;

    @Transactional(readOnly = true)
    CategoryTrends trends(String from, String to, String rawKind) {
        var range = MonthRange.parse(from, to);
        var kind = FinanceInput.isBlank(rawKind) ? TransactionKind.EXPENSE
                : FinanceInput.enumValue(TransactionKind.class, "kind", rawKind);
        if (kind == TransactionKind.TRANSFER) {
            throw new FinanceValidationException("kind must be EXPENSE or INCOME, transfers have no categories");
        }
        var months = range.months();
        var series = transactions.sumByMonthAndCategory(kind, range.firstDay(), range.lastDay()).stream()
                .collect(Collectors.groupingBy(MonthlyCategoryTotal::category,
                        Collectors.toMap(MonthlyCategoryTotal::month, MonthlyCategoryTotal::total)))
                .entrySet().stream()
                .map(entry -> CategorySeries.of(entry.getKey(), months, entry.getValue()))
                .sorted(Comparator.comparing(CategorySeries::total).reversed()
                        .thenComparing(CategorySeries::category))
                .toList();
        var monthTotals = IntStream.range(0, months.size())
                .mapToObj(index -> Money.sum(series.stream().map(category -> category.values().get(index))))
                .toList();
        return new CategoryTrends(kind, FinanceInput.CURRENCY, months.stream().map(YearMonth::toString).toList(),
                monthTotals, series);
    }

    /** values and totals are aligned with months, with 0 for months without transactions. */
    record CategoryTrends(TransactionKind kind, String currency, List<String> months, List<BigDecimal> totals,
                          List<CategorySeries> categories) {
    }

    record CategorySeries(TransactionCategory category, BigDecimal total, List<BigDecimal> values) {

        static CategorySeries of(TransactionCategory category, List<YearMonth> months,
                                 Map<YearMonth, BigDecimal> totals) {
            var values = months.stream().map(month -> totals.getOrDefault(month, Money.ZERO)).toList();
            return new CategorySeries(category, Money.sum(values.stream()), values);
        }
    }
}
