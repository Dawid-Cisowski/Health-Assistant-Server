package com.healthassistant.finance;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@Service
@RequiredArgsConstructor
@Slf4j
class NetWorthService {

    private static final int MAX_BALANCES = 100;
    private static final int MAX_NOTE_LENGTH = 500;

    private final FinanceAccountRepository accounts;
    private final BalanceSnapshotRepository snapshots;
    private final Clock financeClock;

    /** All or nothing: a partially saved month would show a false drop of net worth. */
    @Transactional
    SnapshotResult recordMonth(String rawMonth, List<BalanceInput> inputs) {
        var month = FinanceInput.pastOrPresentMonth("month", rawMonth, LocalDate.now(financeClock));
        if (inputs == null || inputs.isEmpty()) {
            throw new FinanceValidationException("balances is required and cannot be empty");
        }
        if (inputs.size() > MAX_BALANCES) {
            throw new FinanceValidationException("Too many balances, at most " + MAX_BALANCES);
        }
        var accountsById = accounts.findAll().stream()
                .collect(Collectors.toMap(FinanceAccount::getId, Function.identity()));
        var parsed = IntStream.range(0, inputs.size())
                .mapToObj(index -> parse(index, inputs.get(index), accountsById))
                .toList();
        requireUniqueAccounts(parsed);

        var existing = snapshots.findByMonth(month.toString()).stream()
                .collect(Collectors.toMap(BalanceSnapshot::getAccountId, Function.identity()));
        snapshots.saveAllAndFlush(parsed.stream().map(balance -> upsert(existing, month, balance)).toList());

        var corrected = (int) parsed.stream().filter(balance -> existing.containsKey(balance.accountId())).count();
        log.info("Finance snapshot for {}: saved={}, corrected={}", month, parsed.size() - corrected, corrected);
        return new SnapshotResult(parsed.size() - corrected, corrected, NetWorthReport.of(history(), month));
    }

    @Transactional(readOnly = true)
    NetWorthReport current() {
        var history = history();
        if (history.months().isEmpty()) {
            throw new FinanceValidationException(
                    "No balances recorded yet, save them first with financeRecordMonthlySnapshot");
        }
        return NetWorthReport.of(history, history.months().last());
    }

    /** Empty when no balance was recorded for exactly this month. */
    @Transactional(readOnly = true)
    Optional<NetWorthReport> forMonth(YearMonth month) {
        var history = history();
        return history.months().contains(month) ? Optional.of(NetWorthReport.of(history, month)) : Optional.empty();
    }

    @Transactional(readOnly = true)
    NetWorthHistory history(String from, String to) {
        var range = MonthRange.parse(from, to);
        var history = history();
        var points = history.months().subSet(range.from(), true, range.to(), true).stream()
                .map(month -> point(history, month))
                .toList();
        return new NetWorthHistory(FinanceInput.CURRENCY, points);
    }

    private static HistoryPoint point(BalanceHistory history, YearMonth month) {
        var netWorth = history.netWorth(month);
        var change = Optional.ofNullable(history.months().lower(month))
                .map(previous -> netWorth.subtract(history.netWorth(previous)))
                .orElse(null);
        var carriedForward = history.accounts().stream()
                .filter(account -> history.effective(account, month).isPresent()
                        && history.recorded(account, month).isEmpty())
                .map(FinanceAccount::getName)
                .toList();
        return new HistoryPoint(month.toString(), netWorth, change, carriedForward);
    }

    private BalanceHistory history() {
        return BalanceHistory.of(accounts.findAllByOrderByIdAsc(), snapshots.findAll());
    }

    private static ParsedBalance parse(int index, BalanceInput input, Map<Long, FinanceAccount> accountsById) {
        try {
            if (input == null || input.accountId() == null) {
                throw new FinanceValidationException("accountId is required");
            }
            if (!accountsById.containsKey(input.accountId())) {
                throw FinanceAccountService.unknownAccount(input.accountId());
            }
            return new ParsedBalance(input.accountId(),
                    FinanceInput.money("balance", input.balance()),
                    input.contributions() == null ? null : FinanceInput.money("contributions", input.contributions()),
                    FinanceInput.optionalText("note", input.note(), MAX_NOTE_LENGTH));
        } catch (FinanceValidationException e) {
            throw new FinanceValidationException(
                    "balances[" + index + "]: " + e.getMessage() + ". Nothing was saved", e);
        }
    }

    private static void requireUniqueAccounts(List<ParsedBalance> balances) {
        if (balances.stream().map(ParsedBalance::accountId).distinct().count() != balances.size()) {
            throw new FinanceValidationException("Each account can appear only once in balances. Nothing was saved");
        }
    }

    private static BalanceSnapshot upsert(Map<Long, BalanceSnapshot> existing, YearMonth month, ParsedBalance balance) {
        var snapshot = existing.get(balance.accountId());
        if (Objects.isNull(snapshot)) {
            return BalanceSnapshot.record(balance.accountId(), month, balance.balance(), balance.contributions(),
                    balance.note());
        }
        snapshot.correct(balance.balance(), balance.contributions(), balance.note());
        return snapshot;
    }

    private record ParsedBalance(Long accountId, BigDecimal balance, BigDecimal contributions, String note) {
    }

    record BalanceInput(Long accountId, Object balance, Object contributions, String note) {
    }

    record SnapshotResult(int saved, int corrected, NetWorthReport netWorth) {
    }

    record NetWorthHistory(String currency, List<HistoryPoint> months) {
    }

    record HistoryPoint(String month, BigDecimal netWorth, BigDecimal change, List<String> accountsCarriedForward) {
    }
}
