package com.healthassistant.finance;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import static java.time.format.DateTimeFormatter.ISO_OFFSET_DATE_TIME;

@Service
@RequiredArgsConstructor
@Slf4j
class PositionService {

    private static final int MAX_POSITIONS = 500;
    private static final int MAX_TICKER_LENGTH = 30;
    private static final int MAX_INSTRUMENT_NAME_LENGTH = 200;
    private static final int MAX_POSITION_ID_LENGTH = 50;
    private static final int PRICE_SCALE = 8;
    private static final Comparator<PortfolioPosition> LARGEST_FIRST =
            Comparator.comparing(PortfolioPosition::getValuePln).reversed()
                    .thenComparing(PortfolioPosition::getTicker)
                    .thenComparing(PortfolioPosition::getId);

    private final PortfolioPositionRepository positions;
    private final FinanceAccountRepository accounts;
    private final BalanceSnapshotRepository snapshots;
    private final Clock financeClock;

    /** Replaces the whole month, so that a lot sold since the previous import disappears from it. */
    @Transactional
    RecordedPositions record(Long accountId, String rawMonth, List<PositionInput> inputs) {
        var month = FinanceInput.pastOrPresentMonth("month", rawMonth, LocalDate.now(financeClock));
        if (inputs == null || inputs.isEmpty()) {
            throw new FinanceValidationException("positions is required and cannot be empty. Nothing was changed");
        }
        if (inputs.size() > MAX_POSITIONS) {
            throw new FinanceValidationException("Too many positions, at most " + MAX_POSITIONS);
        }
        requireInvestmentAccount(accountId, accounts::findLockedById);
        var parsed = IntStream.range(0, inputs.size())
                .mapToObj(index -> parse(index, inputs.get(index), accountId, month))
                .toList();
        requireUniquePositionIds(parsed);

        var replaced = positions.deleteMonth(accountId, month.toString());
        positions.saveAllAndFlush(parsed);
        log.info("Finance positions for {}: saved={}, replaced={}", month, parsed.size(), replaced);
        return new RecordedPositions(accountId, month.toString(), parsed.size(), totalValue(parsed));
    }

    @Transactional(readOnly = true)
    Positions find(Long accountId, String rawMonth) {
        var month = Optional.ofNullable(rawMonth).filter(value -> !value.isBlank())
                .map(value -> FinanceInput.month("month", value).toString());
        var selected = accountId == null
                ? accounts.findAllByOrderByIdAsc().stream().filter(account -> account.getType().isInvestment()).toList()
                : List.of(requireInvestmentAccount(accountId, accounts::findById));
        return new Positions(FinanceInput.CURRENCY, selected.stream()
                .flatMap(account -> month.or(() -> positions.findLatestMonthOf(account.getId())).stream()
                        .flatMap(effective -> accountPositions(account, effective).stream()))
                .toList());
    }

    @Transactional(readOnly = true)
    PortfolioAllocation allocation(String rawMonth) {
        var month = FinanceInput.isBlank(rawMonth)
                ? positions.findLatestMonth().orElseThrow(() -> new FinanceValidationException(
                        "No positions saved yet, save them first with financeRecordPositions"))
                : FinanceInput.month("month", rawMonth).toString();
        var held = positions.findByMonth(month).stream().sorted(LARGEST_FIRST).toList();
        var total = totalValue(held);
        var byAccountId = held.stream().collect(Collectors.groupingBy(PortfolioPosition::getAccountId));
        var allAccounts = accounts.findAllByOrderByIdAsc();
        return new PortfolioAllocation(month, FinanceInput.CURRENCY, total, totalProfit(held),
                groups(held, PortfolioPosition::getTicker, (ticker, group) -> TickerShare.of(ticker, group, total),
                        Comparator.comparing(TickerShare::valuePln).reversed().thenComparing(TickerShare::ticker)),
                groups(held, PortfolioPosition::getCategory,
                        (category, group) -> CategoryShare.of(category, group, total),
                        Comparator.comparing(CategoryShare::valuePln).reversed()
                                .thenComparing(CategoryShare::category)),
                allAccounts.stream()
                        .filter(account -> byAccountId.containsKey(account.getId()))
                        .map(account -> AccountShare.of(account, byAccountId.get(account.getId()), total))
                        .sorted(Comparator.comparing(AccountShare::valuePln).reversed()
                                .thenComparing(AccountShare::name))
                        .toList(),
                allAccounts.stream()
                        .filter(account -> account.isActive() && account.getType().isInvestment()
                                && !byAccountId.containsKey(account.getId()))
                        .map(FinanceAccount::getName)
                        .toList());
    }

    private Optional<AccountPositions> accountPositions(FinanceAccount account, String month) {
        var held = positions.findByAccountIdAndMonth(account.getId(), month).stream().sorted(LARGEST_FIRST).toList();
        if (held.isEmpty()) {
            return Optional.empty();
        }
        var total = totalValue(held);
        var balance = snapshots.findByAccountIdAndMonth(account.getId(), month).map(BalanceSnapshot::getBalance);
        return Optional.of(new AccountPositions(account.getId(), account.getName(), account.getType(), month, total,
                totalProfit(held), balance.orElse(null), balance.map(value -> value.subtract(total)).orElse(null),
                held.stream().map(position -> PositionView.of(position, total, financeClock.getZone())).toList(),
                groups(held, PortfolioPosition::getTicker, (ticker, lots) -> TickerSummary.of(ticker, lots, total),
                        Comparator.comparing(TickerSummary::valuePln).reversed()
                                .thenComparing(TickerSummary::ticker))));
    }

    private static FinanceAccount requireInvestmentAccount(Long accountId,
                                                           Function<Long, Optional<FinanceAccount>> lookup) {
        if (accountId == null) {
            throw new FinanceValidationException("accountId is required");
        }
        var account = lookup.apply(accountId).orElseThrow(() -> FinanceAccountService.unknownAccount(accountId));
        if (!account.getType().isInvestment()) {
            throw new FinanceValidationException("Account " + accountId + " is of type " + account.getType()
                    + ", positions are kept only for IKE or BROKERAGE accounts");
        }
        return account;
    }

    private PortfolioPosition parse(int index, PositionInput input, Long accountId, YearMonth month) {
        try {
            if (input == null) {
                throw new FinanceValidationException("Position is empty");
            }
            var now = Instant.now();
            return PortfolioPosition.builder()
                    .accountId(accountId)
                    .month(month.toString())
                    .ticker(FinanceInput.text("ticker", input.ticker(), MAX_TICKER_LENGTH).toUpperCase(Locale.ROOT))
                    .instrumentName(FinanceInput.text("instrumentName", input.instrumentName(),
                            MAX_INSTRUMENT_NAME_LENGTH))
                    .category(FinanceInput.enumValue(PositionCategory.class, "category", input.category()))
                    .positionId(positionId(input.positionId()))
                    .openTime(FinanceInput.optionalPastTime("openTime", input.openTime(), financeClock))
                    .volume(FinanceInput.positiveQuantity("volume", input.volume()))
                    .valuePln(nonNegativeValue(input.valuePln()))
                    .currentPrice(optionalPrice("currentPrice", input.currentPrice()))
                    .openPrice(optionalPrice("openPrice", input.openPrice()))
                    .netProfitPln(FinanceInput.money("netProfitPln", input.netProfitPln()))
                    .createdAt(now)
                    .updatedAt(now)
                    .build();
        } catch (FinanceValidationException e) {
            throw new FinanceValidationException(
                    "positions[" + index + "]: " + e.getMessage() + ". Nothing was saved", e);
        }
    }

    /** Kept exactly as sent: masking digits, as in descriptions, could make two ids equal. */
    private static String positionId(String raw) {
        if (FinanceInput.isBlank(raw)) {
            return null;
        }
        var id = raw.strip();
        if (id.length() > MAX_POSITION_ID_LENGTH || id.chars().anyMatch(Character::isISOControl)) {
            throw new FinanceValidationException("positionId must be at most " + MAX_POSITION_ID_LENGTH
                    + " characters, without line breaks");
        }
        if (FinanceText.containsBankAccountNumber(id)) {
            throw new FinanceValidationException("positionId contains a bank account number, remove it");
        }
        return id;
    }

    private static BigDecimal nonNegativeValue(Object raw) {
        var value = FinanceInput.money("valuePln", raw);
        if (value.signum() < 0) {
            throw new FinanceValidationException("valuePln cannot be negative");
        }
        return value;
    }

    private static BigDecimal optionalPrice(String field, Object raw) {
        return raw == null ? null : FinanceInput.positiveQuantity(field, raw);
    }

    private static void requireUniquePositionIds(List<PortfolioPosition> parsed) {
        var repeated = parsed.stream()
                .map(PortfolioPosition::getPositionId)
                .filter(Objects::nonNull)
                .collect(Collectors.groupingBy(Function.identity(), Collectors.counting()))
                .entrySet().stream()
                .filter(entry -> entry.getValue() > 1)
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
        if (!repeated.isEmpty()) {
            throw new FinanceValidationException("Each positionId can appear only once in positions, repeated: "
                    + String.join(", ", repeated) + ". Nothing was saved");
        }
    }

    private static <K, V> List<V> groups(List<PortfolioPosition> held, Function<PortfolioPosition, K> key,
                                         BiFunction<K, List<PortfolioPosition>, V> toShare,
                                         Comparator<V> order) {
        return held.stream().collect(Collectors.groupingBy(key)).entrySet().stream()
                .map(entry -> toShare.apply(entry.getKey(), entry.getValue()))
                .sorted(order)
                .toList();
    }

    private static BigDecimal totalValue(Collection<PortfolioPosition> held) {
        return Money.sum(held.stream().map(PortfolioPosition::getValuePln));
    }

    private static BigDecimal totalVolume(Collection<PortfolioPosition> held) {
        return held.stream().map(PortfolioPosition::getVolume).reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    private static BigDecimal totalProfit(Collection<PortfolioPosition> held) {
        return Money.sum(held.stream().map(PortfolioPosition::getNetProfitPln));
    }

    record PositionInput(String ticker, String instrumentName, String category, String positionId, String openTime,
                         Object volume, Object valuePln, Object currentPrice, Object openPrice, Object netProfitPln) {
    }

    record RecordedPositions(Long accountId, String month, int saved, BigDecimal totalValuePln) {
    }

    record Positions(String currency, List<AccountPositions> accounts) {
    }

    record AccountPositions(Long accountId, String name, AccountType type, String month, BigDecimal totalValuePln,
                            BigDecimal totalNetProfitPln, BigDecimal accountBalance, BigDecimal cashPln,
                            List<PositionView> positions, List<TickerSummary> byTicker) {
    }

    record PositionView(String ticker, String instrumentName, PositionCategory category, String positionId,
                        String openTime, BigDecimal volume, BigDecimal valuePln, BigDecimal sharePercent, BigDecimal currentPrice, BigDecimal openPrice,
                        BigDecimal netProfitPln) {

        static PositionView of(PortfolioPosition position, BigDecimal total, ZoneId zone) {
            var openTime = position.getOpenTime();
            return new PositionView(position.getTicker(), position.getInstrumentName(), position.getCategory(),
                    position.getPositionId(),
                    openTime == null ? null : ISO_OFFSET_DATE_TIME.format(openTime.atZone(zone)),
                    position.getVolume(), position.getValuePln(), Money.percentOf(position.getValuePln(), total),
                    position.getCurrentPrice(), position.getOpenPrice(), position.getNetProfitPln());
        }
    }

    record TickerSummary(String ticker, String instrumentName, PositionCategory category, int lotCount,
                         BigDecimal volume, BigDecimal valuePln, BigDecimal sharePercent, BigDecimal averageOpenPrice,
                         BigDecimal netProfitPln) {

        static TickerSummary of(String ticker, List<PortfolioPosition> lots, BigDecimal total) {
            var value = totalValue(lots);
            var volume = totalVolume(lots);
            return new TickerSummary(ticker, lots.getFirst().getInstrumentName(), lots.getFirst().getCategory(),
                    lots.size(), volume, value, Money.percentOf(value, total), averageOpenPrice(lots, volume),
                    totalProfit(lots));
        }

        /** An average over only some of the lots would be misleading, so one unknown price makes it unknown. */
        private static BigDecimal averageOpenPrice(List<PortfolioPosition> lots, BigDecimal volume) {
            if (lots.stream().anyMatch(lot -> lot.getOpenPrice() == null)) {
                return null;
            }
            return lots.stream().map(lot -> lot.getOpenPrice().multiply(lot.getVolume()))
                    .reduce(BigDecimal.ZERO, BigDecimal::add)
                    .divide(volume, PRICE_SCALE, RoundingMode.HALF_UP);
        }
    }

    record PortfolioAllocation(String month, String currency, BigDecimal totalValuePln, BigDecimal totalNetProfitPln,
                               List<TickerShare> byTicker, List<CategoryShare> byCategory,
                               List<AccountShare> byAccount, List<String> accountsWithoutPositions) {
    }

    record TickerShare(String ticker, String instrumentName, BigDecimal volume, BigDecimal valuePln,
                       BigDecimal sharePercent, BigDecimal netProfitPln) {

        static TickerShare of(String ticker, List<PortfolioPosition> held, BigDecimal total) {
            var value = totalValue(held);
            return new TickerShare(ticker, held.getFirst().getInstrumentName(),
                    totalVolume(held), value, Money.percentOf(value, total), totalProfit(held));
        }
    }

    record CategoryShare(PositionCategory category, BigDecimal valuePln, BigDecimal sharePercent,
                         BigDecimal netProfitPln) {

        static CategoryShare of(PositionCategory category, List<PortfolioPosition> held, BigDecimal total) {
            var value = totalValue(held);
            return new CategoryShare(category, value, Money.percentOf(value, total), totalProfit(held));
        }
    }

    record AccountShare(Long accountId, String name, AccountType type, BigDecimal valuePln, BigDecimal sharePercent,
                        BigDecimal netProfitPln) {

        static AccountShare of(FinanceAccount account, List<PortfolioPosition> held, BigDecimal total) {
            var value = totalValue(held);
            return new AccountShare(account.getId(), account.getName(), account.getType(), value,
                    Money.percentOf(value, total), totalProfit(held));
        }
    }
}
