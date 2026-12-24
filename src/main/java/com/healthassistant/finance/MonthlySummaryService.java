package com.healthassistant.finance;

import com.healthassistant.finance.FinanceTransactionService.TransactionView;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
class MonthlySummaryService {

    private static final int TOP_EXPENSES = 10;
    private static final LocalDate BEGINNING = LocalDate.of(2000, 1, 1);

    private final FinanceTransactionRepository transactions;
    private final FinanceAccountRepository accounts;
    private final BalanceSnapshotRepository snapshots;
    private final NetWorthService netWorthService;
    private final Clock financeClock;

    @Transactional(readOnly = true)
    MonthlySummary summarize(String rawMonth) {
        var today = LocalDate.now(financeClock);
        var month = FinanceInput.pastOrPresentMonth("month", rawMonth, today);
        var current = ofMonth(month);
        var previous = ofMonth(month.minusMonths(1));
        var lastDay = month.atEndOfMonth();
        var countedUntil = lastDay.isAfter(today) ? today : lastDay;
        var expenses = only(current, FinanceTransaction::isSpending);
        var income = only(current, MonthlySummaryService::isIncome);
        var transfers = only(current, transaction -> transaction.getKind() == TransactionKind.TRANSFER);
        var netWorth = netWorthService.forMonth(month);

        return new MonthlySummary(month.toString(), FinanceInput.CURRENCY, lastDay.isAfter(today),
                current.size(),
                Totals.compare(expenses, only(previous, FinanceTransaction::isSpending)),
                Totals.compare(income, only(previous, MonthlySummaryService::isIncome)),
                sumOf(income).subtract(sumOf(expenses)),
                sumOf(transfers),
                medianDaily(expenses, month, countedUntil),
                topExpenses(expenses),
                cash(current, month),
                netWorth.orElse(null),
                netWorth.isPresent() ? null : "No balances recorded for " + month
                        + ", save them with financeRecordMonthlySnapshot to see net worth");
    }

    private List<FinanceTransaction> ofMonth(YearMonth month) {
        return transactions.findByDateBetween(month.atDay(1), month.atEndOfMonth());
    }

    private Cash cash(List<FinanceTransaction> current, YearMonth month) {
        var cashAccountIds = accounts.findAll().stream()
                .filter(account -> account.getType() == AccountType.CASH)
                .map(FinanceAccount::getId)
                .collect(Collectors.toSet());
        var withdrawals = only(current, FinanceTransaction::isAtmWithdrawal);
        var spent = only(current, transaction -> transaction.isSpending()
                && (transaction.getSource() == TransactionSource.CASH
                    || cashAccountIds.contains(transaction.getAccountId())));
        var baseline = lastCashBalance(cashAccountIds, month);
        var flowStart = baseline.map(known -> known.month().plusMonths(1).atDay(1)).orElse(BEGINNING);
        var balance = baseline.map(CashBalance::amount).orElse(Money.ZERO)
                .add(transactions.sumCashFlow(flowStart, month.atEndOfMonth()));
        return new Cash(sumOf(withdrawals), withdrawals.size(), sumOf(spent), spent.size(), balance,
                baseline.filter(known -> known.month().equals(month)).isEmpty(),
                baseline.map(known -> known.month().toString()).orElse(null));
    }

    /** Counted cash is the truth; without it the balance is derived from all recorded cash movements. */
    private Optional<CashBalance> lastCashBalance(Set<Long> cashAccountIds, YearMonth month) {
        return snapshots.findAll().stream()
                .filter(snapshot -> cashAccountIds.contains(snapshot.getAccountId()))
                .filter(snapshot -> !snapshot.yearMonth().isAfter(month))
                .collect(Collectors.groupingBy(BalanceSnapshot::yearMonth))
                .entrySet().stream()
                .max(Map.Entry.comparingByKey())
                .map(latest -> new CashBalance(latest.getKey(),
                        Money.sum(latest.getValue().stream().map(BalanceSnapshot::getBalance))));
    }

    private static BigDecimal medianDaily(List<FinanceTransaction> expenses, YearMonth month, LocalDate until) {
        var byDay = expenses.stream().collect(Collectors.groupingBy(FinanceTransaction::getDate,
                Collectors.reducing(Money.ZERO, FinanceTransaction::getAmount, BigDecimal::add)));
        return Money.median(IntStream.rangeClosed(1, until.getDayOfMonth())
                .mapToObj(day -> byDay.getOrDefault(month.atDay(day), Money.ZERO)));
    }

    private static List<TransactionView> topExpenses(List<FinanceTransaction> expenses) {
        return expenses.stream()
                .sorted(Comparator.comparing(FinanceTransaction::getAmount).reversed()
                        .thenComparing(FinanceTransaction::getDate)
                        .thenComparing(FinanceTransaction::getId))
                .limit(TOP_EXPENSES)
                .map(TransactionView::of)
                .toList();
    }

    private static boolean isIncome(FinanceTransaction transaction) {
        return transaction.getKind() == TransactionKind.INCOME;
    }

    private static List<FinanceTransaction> only(Collection<FinanceTransaction> all,
                                                 Predicate<FinanceTransaction> condition) {
        return all.stream().filter(condition).toList();
    }

    private static BigDecimal sumOf(Collection<FinanceTransaction> selected) {
        return Money.sum(selected.stream().map(FinanceTransaction::getAmount));
    }

    private record CashBalance(YearMonth month, BigDecimal amount) {
    }

    /**
     * expenses exclude transfers and ATM withdrawals but include cash spending; medianDailyExpenses counts days
     * without any expense as zero.
     */
    record MonthlySummary(String month, String currency, boolean monthInProgress, int transactionCount,
                          Totals expenses, Totals income, BigDecimal incomeMinusExpenses, BigDecimal ownTransfers,
                          BigDecimal medianDailyExpenses, List<TransactionView> topExpenses, Cash cash,
                          NetWorthReport netWorth, String netWorthNote) {
    }

    record Cash(BigDecimal withdrawnFromAtm, int withdrawalCount, BigDecimal spentInCash, int cashExpenseCount,
                BigDecimal balance, boolean balanceEstimated, String lastCountedInMonth) {
    }

    record Totals(BigDecimal total, int count, BigDecimal previousMonthTotal, BigDecimal change,
                  BigDecimal changePercent, List<CategoryTotal> byCategory) {

        static Totals compare(List<FinanceTransaction> current, List<FinanceTransaction> previous) {
            var total = sumOf(current);
            var previousTotal = sumOf(previous);
            var currentByCategory = byCategory(current);
            var previousByCategory = byCategory(previous);
            var categories = Stream.concat(currentByCategory.keySet().stream(), previousByCategory.keySet().stream())
                    .distinct()
                    .map(category -> CategoryTotal.compare(category, currentByCategory.getOrDefault(category, List.of()),
                            previousByCategory.getOrDefault(category, List.of()), total))
                    .sorted(Comparator.comparing(CategoryTotal::total).reversed()
                            .thenComparing(CategoryTotal::category))
                    .toList();
            return new Totals(total, current.size(), previousTotal, total.subtract(previousTotal),
                    Money.percentOf(total.subtract(previousTotal), previousTotal), categories);
        }

        private static Map<TransactionCategory, List<FinanceTransaction>> byCategory(List<FinanceTransaction> list) {
            return list.stream().collect(Collectors.groupingBy(FinanceTransaction::getCategory));
        }
    }

    record CategoryTotal(TransactionCategory category, BigDecimal total, int count, BigDecimal sharePercent,
                         BigDecimal previousMonthTotal, BigDecimal change, BigDecimal changePercent) {

        static CategoryTotal compare(TransactionCategory category, List<FinanceTransaction> current,
                                     List<FinanceTransaction> previous, BigDecimal overall) {
            var total = sumOf(current);
            var previousTotal = sumOf(previous);
            var change = total.subtract(previousTotal);
            return new CategoryTotal(category, total, current.size(), Money.percentOf(total, overall), previousTotal,
                    change, Money.percentOf(change, previousTotal));
        }
    }
}
