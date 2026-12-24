package com.healthassistant.finance;

import com.healthassistant.finance.TransactionParser.TransactionInput;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@Service
@RequiredArgsConstructor
@Slf4j
class FinanceTransactionService {

    static final int MAX_IMPORT_SIZE = 500;

    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 500;

    private final FinanceTransactionRepository transactions;
    private final FinanceAccountRepository accounts;
    private final CategorizationRuleRepository rules;
    private final TransactionWriter writer;
    private final Clock financeClock;

    @Transactional
    ImportResult importBatch(List<TransactionInput> inputs) {
        if (inputs == null || inputs.isEmpty()) {
            throw new FinanceValidationException("transactions is required and cannot be empty");
        }
        if (inputs.size() > MAX_IMPORT_SIZE) {
            throw new FinanceValidationException("Too many transactions: " + inputs.size() + ", send at most "
                    + MAX_IMPORT_SIZE + " per call. Nothing was imported");
        }
        var parser = parser();
        var parsed = IntStream.range(0, inputs.size())
                .mapToObj(index -> parse(parser, index, inputs.get(index)))
                .toList();
        var valid = parsed.stream().map(ParsedItem::transaction).filter(Objects::nonNull).toList();
        var errors = parsed.stream().map(ParsedItem::error).filter(Objects::nonNull).toList();
        var imported = writer.insertNew(valid);
        var result = new ImportResult(inputs.size(), imported, valid.size() - imported, errors.size(), errors);
        log.info("Finance import: received={}, imported={}, skippedDuplicates={}, failed={}",
                result.received(), result.imported(), result.skippedDuplicates(), result.failed());
        return result;
    }

    @Transactional
    RecordResult recordExpense(String date, BigDecimal amount, String description, String category, Long accountId,
                               String source, String idempotencyKey) {
        var effectiveSource = FinanceInput.isBlank(source) ? TransactionSource.MANUAL.name() : source;
        if (TransactionSource.BANK_EXPORTS.contains(
                FinanceInput.enumValue(TransactionSource.class, "source", effectiveSource))) {
            throw new FinanceValidationException(
                    "source must be MANUAL or CASH; use financeImportTransactions for bank exports");
        }
        var key = FinanceInput.isBlank(idempotencyKey) ? "manual-" + UUID.randomUUID() : idempotencyKey;
        var transaction = parser().parse(new TransactionInput(date, amount, TransactionKind.EXPENSE.name(), category,
                description, accountId, effectiveSource, key));
        var created = writer.insertNew(List.of(transaction)) == 1;
        var stored = transactions.findByIdempotencyKey(transaction.idempotencyKey()).orElseThrow();
        log.info("Finance expense recorded: id={}, created={}", stored.getId(), created);
        return new RecordResult(created, TransactionView.of(stored));
    }

    @Transactional(readOnly = true)
    TransactionList find(String from, String to, String category, Long accountId, String kind, Integer limit) {
        var fromDate = FinanceInput.optionalDate("from", from);
        var toDate = FinanceInput.optionalDate("to", to);
        if (fromDate != null && toDate != null && fromDate.isAfter(toDate)) {
            throw new FinanceValidationException("from cannot be after to");
        }
        var maxResults = limit == null ? DEFAULT_LIMIT : limit;
        if (maxResults < 1 || maxResults > MAX_LIMIT) {
            throw new FinanceValidationException("limit must be between 1 and " + MAX_LIMIT);
        }
        if (accountId != null && !accounts.existsById(accountId)) {
            throw FinanceAccountService.unknownAccount(accountId);
        }
        var filters = Specification.allOf(
                from(fromDate),
                to(toDate),
                equal("category", FinanceInput.optionalEnum(TransactionCategory.class, "category", category)),
                equal("accountId", accountId),
                equal("kind", FinanceInput.optionalEnum(TransactionKind.class, "kind", kind)));
        var page = transactions.findAll(filters,
                PageRequest.of(0, maxResults, Sort.by(Sort.Direction.DESC, "date", "id")));
        return new TransactionList(page.getTotalElements(), page.getNumberOfElements(), page.hasNext(),
                page.getContent().stream().map(TransactionView::of).toList());
    }

    private TransactionParser parser() {
        return new TransactionParser(
                LocalDate.now(financeClock),
                accounts.findAll().stream().map(FinanceAccount::getId).collect(Collectors.toSet()),
                Categorizer.of(rules.findAll()));
    }

    private static ParsedItem parse(TransactionParser parser, int index, TransactionInput input) {
        try {
            return new ParsedItem(parser.parse(input), null);
        } catch (FinanceValidationException e) {
            return new ParsedItem(null,
                    new ImportError(index, input == null ? null : input.idempotencyKey(), e.getMessage()));
        }
    }

    private static Specification<FinanceTransaction> from(LocalDate date) {
        return (root, query, builder) -> date == null ? null : builder.greaterThanOrEqualTo(root.get("date"), date);
    }

    private static Specification<FinanceTransaction> to(LocalDate date) {
        return (root, query, builder) -> date == null ? null : builder.lessThanOrEqualTo(root.get("date"), date);
    }

    private static Specification<FinanceTransaction> equal(String field, Object value) {
        return (root, query, builder) -> value == null ? null : builder.equal(root.get(field), value);
    }

    private record ParsedItem(NewTransaction transaction, ImportError error) {
    }

    record ImportError(int index, String idempotencyKey, String error) {
    }

    record ImportResult(int received, int imported, int skippedDuplicates, int failed, List<ImportError> errors) {
    }

    record RecordResult(boolean created, TransactionView transaction) {
    }

    record TransactionList(long totalMatching, int returned, boolean truncated, List<TransactionView> transactions) {
    }

    record TransactionView(Long id, LocalDate date, BigDecimal amount, TransactionKind kind,
                           TransactionCategory category, String description, Long accountId, TransactionSource source,
                           boolean atmWithdrawal) {

        static TransactionView of(FinanceTransaction transaction) {
            return new TransactionView(transaction.getId(), transaction.getDate(), transaction.getAmount(),
                    transaction.getKind(), transaction.getCategory(), transaction.getDescription(),
                    transaction.getAccountId(), transaction.getSource(), transaction.isAtmWithdrawal());
        }
    }
}
