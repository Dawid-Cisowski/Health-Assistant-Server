package com.healthassistant.finance;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * Inserts a whole batch with one statement (one round trip to Cloud SQL). ON CONFLICT makes repeated and
 * concurrent imports of the same rows harmless.
 */
@Component
@RequiredArgsConstructor
class TransactionWriter {

    private static final String INSERT = """
            INSERT INTO finance_transactions
                (date, amount, kind, category, description, account_id, source, idempotency_key, atm_withdrawal)
            SELECT t.date::date, t.amount::numeric, t.kind, t.category, t.description, t.account_id::bigint,
                   t.source, t.idempotency_key, t.atm_withdrawal::boolean
            FROM unnest(?::text[], ?::text[], ?::text[], ?::text[], ?::text[], ?::text[], ?::text[], ?::text[], ?::text[])
                AS t(date, amount, kind, category, description, account_id, source, idempotency_key, atm_withdrawal)
            ON CONFLICT (idempotency_key) DO NOTHING
            """;

    private static final List<Function<NewTransaction, Object>> COLUMNS = List.of(
            NewTransaction::date,
            transaction -> transaction.amount().toPlainString(),
            NewTransaction::kind,
            NewTransaction::category,
            NewTransaction::description,
            NewTransaction::accountId,
            NewTransaction::source,
            NewTransaction::idempotencyKey,
            NewTransaction::isAtmWithdrawal);

    private final JdbcTemplate jdbcTemplate;

    /** Returns the number of rows inserted; the remaining ones were already stored or repeated in the batch. */
    int insertNew(List<NewTransaction> transactions) {
        if (transactions.isEmpty()) {
            return 0;
        }
        return jdbcTemplate.update(INSERT, COLUMNS.stream()
                .map(column -> columnValues(transactions, column))
                .toArray());
    }

    private static Object columnValues(List<NewTransaction> transactions, Function<NewTransaction, Object> column) {
        return transactions.stream()
                .map(column)
                .map(value -> Objects.toString(value, null))
                .toArray(String[]::new);
    }
}
