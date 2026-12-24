package com.healthassistant.finance;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.stream.Collectors;

/**
 * Monthly balances of all accounts. An account without a balance for some month keeps its last known one, so that
 * a forgotten entry does not look like lost money. A closed account stops counting after its last balance.
 */
final class BalanceHistory {

    private final List<FinanceAccount> accounts;
    private final Map<Long, NavigableMap<YearMonth, BalanceSnapshot>> byAccount;
    private final NavigableSet<YearMonth> months;

    private BalanceHistory(List<FinanceAccount> accounts, Collection<BalanceSnapshot> snapshots) {
        this.accounts = accounts;
        this.byAccount = snapshots.stream().collect(Collectors.groupingBy(BalanceSnapshot::getAccountId,
                Collectors.toMap(BalanceSnapshot::yearMonth, snapshot -> snapshot, (first, second) -> second,
                        TreeMap::new)));
        this.months = snapshots.stream().map(BalanceSnapshot::yearMonth).collect(Collectors.toCollection(TreeSet::new));
    }

    static BalanceHistory of(List<FinanceAccount> accounts, Collection<BalanceSnapshot> snapshots) {
        return new BalanceHistory(accounts, snapshots);
    }

    List<FinanceAccount> accounts() {
        return accounts;
    }

    NavigableSet<YearMonth> months() {
        return months;
    }

    Optional<BalanceSnapshot> recorded(FinanceAccount account, YearMonth month) {
        return Optional.ofNullable(snapshotsOf(account).get(month));
    }

    Optional<BalanceSnapshot> effective(FinanceAccount account, YearMonth month) {
        var snapshots = snapshotsOf(account);
        if (snapshots.isEmpty() || !account.isActive() && month.isAfter(snapshots.lastKey())) {
            return Optional.empty();
        }
        return Optional.ofNullable(snapshots.floorEntry(month)).map(Map.Entry::getValue);
    }

    BigDecimal netWorth(YearMonth month) {
        return Money.sum(accounts.stream()
                .flatMap(account -> effective(account, month).stream())
                .map(BalanceSnapshot::getBalance));
    }

    private NavigableMap<YearMonth, BalanceSnapshot> snapshotsOf(FinanceAccount account) {
        return byAccount.getOrDefault(account.getId(), new TreeMap<>());
    }
}
