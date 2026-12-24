package com.healthassistant.finance;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.stream.Stream;

/** Net worth at the end of one month with everything needed to comment on it. */
record NetWorthReport(String month, String currency, BigDecimal netWorth, Change monthOverMonth, Change yearToDate,
                      Investments investments, List<AccountBalance> accounts, List<String> notes) {

    static NetWorthReport of(BalanceHistory history, YearMonth month) {
        var previous = Optional.ofNullable(history.months().lower(month));
        var balances = history.accounts().stream()
                .flatMap(account -> AccountBalance.of(history, account, month, previous).stream())
                .toList();
        return new NetWorthReport(month.toString(), FinanceInput.CURRENCY, history.netWorth(month),
                previous.map(baseline -> Change.between(history, baseline, month)).orElse(null),
                yearBaseline(history, month).map(baseline -> Change.between(history, baseline, month)).orElse(null),
                Investments.of(balances), balances, notes(balances, previous));
    }

    /** Last known state before January, or the first one of the year when tracking started later. */
    private static Optional<YearMonth> yearBaseline(BalanceHistory history, YearMonth month) {
        var january = month.withMonth(1);
        return Optional.ofNullable(history.months().lower(january))
                .or(() -> Optional.ofNullable(history.months().ceiling(january)).filter(first -> first.isBefore(month)));
    }

    private static List<String> notes(List<AccountBalance> balances, Optional<YearMonth> previous) {
        var carriedForward = balances.stream()
                .filter(AccountBalance::carriedForward)
                .map(balance -> "No balance recorded for '" + balance.name() + "' this month, using the one from "
                        + balance.balanceMonth());
        var addedNow = balances.stream()
                .filter(balance -> previous.isPresent() && balance.previousBalance() == null)
                .map(balance -> "'" + balance.name() + "' has no earlier balance, so its whole balance counts as an "
                        + "increase of net worth");
        return Stream.concat(carriedForward, addedNow).toList();
    }

    record Change(String sinceMonth, BigDecimal previousNetWorth, BigDecimal amount, BigDecimal percent) {

        static Change between(BalanceHistory history, YearMonth baseline, YearMonth month) {
            var before = history.netWorth(baseline);
            var amount = history.netWorth(month).subtract(before);
            return new Change(baseline.toString(), before, amount, Money.percentOf(amount, before));
        }
    }

    /**
     * contributions and result cover this month only. The result (change minus contributions) is known only when both
     * this and the previous calendar month were recorded and contributions were given.
     */
    record AccountBalance(Long accountId, String name, AccountType type, BigDecimal balance, String balanceMonth,
                          boolean carriedForward, BigDecimal previousBalance, BigDecimal change,
                          BigDecimal changePercent, BigDecimal contributions, BigDecimal investmentResult,
                          String note) {

        static Optional<AccountBalance> of(BalanceHistory history, FinanceAccount account, YearMonth month,
                                           Optional<YearMonth> previousMonth) {
            return history.effective(account, month).map(snapshot -> {
                var current = history.recorded(account, month);
                var before = previousMonth.flatMap(previous -> history.effective(account, previous))
                        .map(BalanceSnapshot::getBalance).orElse(null);
                var change = before == null ? null : snapshot.getBalance().subtract(before);
                var contributions = current.map(BalanceSnapshot::getContributions).orElse(null);
                return new AccountBalance(account.getId(), account.getName(), account.getType(), snapshot.getBalance(),
                        snapshot.getMonth(), current.isEmpty(), before, change,
                        change == null ? null : Money.percentOf(change, before), contributions,
                        investmentResult(history, account, month, contributions),
                        current.map(BalanceSnapshot::getNote).orElse(null));
            });
        }

        private static BigDecimal investmentResult(BalanceHistory history, FinanceAccount account, YearMonth month,
                                                   BigDecimal contributions) {
            if (!account.getType().isInvestment() || contributions == null) {
                return null;
            }
            return history.recorded(account, month)
                    .flatMap(now -> history.recorded(account, month.minusMonths(1))
                            .map(before -> now.getBalance().subtract(before.getBalance()).subtract(contributions)))
                    .orElse(null);
        }
    }

    /** IKE and brokerage accounts together; accounts with an unknown result are listed, not silently treated as 0. */
    record Investments(BigDecimal balance, BigDecimal contributions, BigDecimal result,
                       List<String> accountsWithUnknownResult) {

        static Investments of(List<AccountBalance> balances) {
            var investments = balances.stream().filter(balance -> balance.type().isInvestment()).toList();
            if (investments.isEmpty()) {
                return null;
            }
            return new Investments(
                    Money.sum(investments.stream().map(AccountBalance::balance)),
                    Money.sum(investments.stream().map(AccountBalance::contributions).filter(Objects::nonNull)),
                    Money.sum(investments.stream().map(AccountBalance::investmentResult).filter(Objects::nonNull)),
                    investments.stream().filter(balance -> balance.investmentResult() == null)
                            .map(AccountBalance::name).toList());
        }
    }
}
