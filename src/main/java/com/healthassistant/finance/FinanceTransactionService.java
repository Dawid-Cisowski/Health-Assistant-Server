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
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

@Service
@RequiredArgsConstructor
@Slf4j
class FinanceTransactionService {

    static final int MAX_IMPORT_SIZE = 500;
    static final int MAX_DELETE_SIZE = 500;

    private static final int DEFAULT_LIMIT = 100;
    private static final int MAX_LIMIT = 500;
    private static final int MAX_REASON_LENGTH = 500;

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
        var plan = planImport(valid);
        var imported = writer.insertNew(plan.toInsert());
        var skippedDuplicates = valid.size() - imported;
        var result = new ImportResult(
                inputs.size(),
                imported,
                skippedDuplicates,
                plan.skippedContentDuplicates(),
                errors.size(),
                errors);
        log.info("Finance import: received={}, imported={}, skippedDuplicates={}, skippedContentDuplicates={}, failed={}",
                result.received(), result.imported(), result.skippedDuplicates(),
                result.skippedContentDuplicates(), result.failed());
        return result;
    }

    @Transactional
    DeleteResult deleteTransactions(List<Long> transactionIds, String reason) {
        if (transactionIds == null || transactionIds.isEmpty()) {
            throw new FinanceValidationException("transactionIds is required and cannot be empty");
        }
        if (transactionIds.size() > MAX_DELETE_SIZE) {
            throw new FinanceValidationException("Too many transactionIds: " + transactionIds.size()
                    + ", send at most " + MAX_DELETE_SIZE + " per call. Nothing was deleted");
        }
        if (transactionIds.stream().anyMatch(id -> id == null || id <= 0)) {
            throw new FinanceValidationException("Every transactionId must be a positive integer");
        }
        var cleanReason = FinanceInput.text("reason", reason, MAX_REASON_LENGTH);
        var uniqueIds = transactionIds.stream().distinct().toList();
        var existingIds = transactions.findExistingIds(uniqueIds);
        var toDelete = uniqueIds.stream().filter(existingIds::contains).toList();
        var notFound = uniqueIds.stream().filter(id -> !existingIds.contains(id)).toList();
        var deleted = toDelete.isEmpty() ? 0 : transactions.deleteAllByIdIn(toDelete);
        log.info("Finance transactions deleted: deleted={}, notFound={}, deletedIds={}, reason={}",
                deleted, notFound.size(), toDelete, cleanReason);
        return new DeleteResult(deleted, notFound);
    }

    @Transactional(readOnly = true)
    DuplicateReport findDuplicates(String rawMonth, Long accountId) {
        var month = FinanceInput.month("month", rawMonth);
        if (accountId != null && !accounts.existsById(accountId)) {
            throw FinanceAccountService.unknownAccount(accountId);
        }
        var from = month.atDay(1);
        var to = month.atEndOfMonth();
        var stored = accountId == null
                ? transactions.findByDateBetween(from, to)
                : transactions.findByAccountIdAndDateBetween(accountId, from, to);

        var grouped = stored.stream().collect(Collectors.groupingBy(
                TransactionContentKey::of,
                LinkedHashMap::new,
                Collectors.toList()));

        var itemOrder = Comparator.comparing(FinanceTransaction::getCreatedAt,
                        Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(FinanceTransaction::getId);

        var groups = grouped.entrySet().stream()
                .filter(entry -> entry.getValue().size() > 1)
                .map(entry -> toDuplicateGroup(entry.getKey(), entry.getValue(), itemOrder))
                .sorted(Comparator.comparing(DuplicateGroup::date)
                        .thenComparing(DuplicateGroup::accountId, Comparator.nullsFirst(Comparator.naturalOrder()))
                        .thenComparing(DuplicateGroup::amount, Comparator.reverseOrder())
                        .thenComparing(DuplicateGroup::normalizedDescription))
                .toList();

        var suggestedDeleteCount = groups.stream().mapToInt(group -> group.suggestedDeleteIds().size()).sum();
        log.info("Finance duplicate report: month={}, accountId={}, groups={}, suggestedDeletes={}",
                month, accountId, groups.size(), suggestedDeleteCount);
        return new DuplicateReport(month.toString(), accountId, groups.size(), suggestedDeleteCount, groups);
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

    private ImportPlan planImport(List<NewTransaction> valid) {
        if (valid.isEmpty()) {
            return new ImportPlan(List.of(), 0);
        }
        var uniqueByKey = deduplicateByIdempotencyKey(valid);
        var existingKeys = transactions.findExistingIdempotencyKeys(
                uniqueByKey.stream().map(NewTransaction::idempotencyKey).toList());

        var hasNewByKey = uniqueByKey.stream().anyMatch(item -> !existingKeys.contains(item.idempotencyKey()));
        if (!hasNewByKey) {
            return new ImportPlan(List.of(), 0);
        }

        var dates = uniqueByKey.stream().map(NewTransaction::date).collect(Collectors.toSet());
        var existingContentCounts = transactions.findByDateIn(dates).stream()
                .collect(Collectors.groupingBy(TransactionContentKey::of, Collectors.counting()));

        var groupedBatch = uniqueByKey.stream().collect(Collectors.groupingBy(
                TransactionContentKey::of,
                LinkedHashMap::new,
                Collectors.toList()));

        var toInsert = new ArrayList<NewTransaction>();
        var skippedContentDuplicates = 0;

        for (var entry : groupedBatch.entrySet()) {
            var batchItems = entry.getValue();
            var newByKey = batchItems.stream()
                    .filter(item -> !existingKeys.contains(item.idempotencyKey()))
                    .toList();
            if (newByKey.isEmpty()) {
                continue;
            }
            var dbCount = existingContentCounts.getOrDefault(entry.getKey(), 0L);
            var surplus = Math.max(0L, (long) batchItems.size() - dbCount);
            var toAdd = (int) Math.min(newByKey.size(), surplus);
            toInsert.addAll(newByKey.subList(0, toAdd));
            skippedContentDuplicates += newByKey.size() - toAdd;
        }
        return new ImportPlan(List.copyOf(toInsert), skippedContentDuplicates);
    }

    private static List<NewTransaction> deduplicateByIdempotencyKey(List<NewTransaction> valid) {
        var seenKeys = new HashSet<String>();
        var result = new ArrayList<NewTransaction>(valid.size());
        for (var item : valid) {
            if (seenKeys.add(item.idempotencyKey())) {
                result.add(item);
            }
        }
        return result;
    }

    private static DuplicateGroup toDuplicateGroup(TransactionContentKey key,
                                                   List<FinanceTransaction> items,
                                                   Comparator<FinanceTransaction> itemOrder) {
        var sorted = items.stream().sorted(itemOrder).toList();
        var keepId = sorted.getFirst().getId();
        var deleteIds = sorted.subList(1, sorted.size()).stream().map(FinanceTransaction::getId).toList();
        var views = sorted.stream().map(DuplicateTransaction::of).toList();
        return new DuplicateGroup(
                key.accountId(),
                key.date(),
                key.amount(),
                key.kind(),
                key.normalizedDescription(),
                sorted.size(),
                keepId,
                deleteIds,
                views);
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

    private record ImportPlan(List<NewTransaction> toInsert, int skippedContentDuplicates) {
    }

    record ImportError(int index, String idempotencyKey, String error) {
    }

    record ImportResult(int received, int imported, int skippedDuplicates, int skippedContentDuplicates,
                        int failed, List<ImportError> errors) {
    }

    record DeleteResult(int deleted, List<Long> notFound) {
    }

    record DuplicateTransaction(Long id, String description, TransactionCategory category,
                                TransactionSource source, String idempotencyKey, Instant createdAt) {

        static DuplicateTransaction of(FinanceTransaction transaction) {
            return new DuplicateTransaction(
                    transaction.getId(),
                    transaction.getDescription(),
                    transaction.getCategory(),
                    transaction.getSource(),
                    transaction.getIdempotencyKey(),
                    transaction.getCreatedAt());
        }
    }

    record DuplicateGroup(Long accountId, LocalDate date, BigDecimal amount, TransactionKind kind,
                          String normalizedDescription, int count, Long suggestedKeepId,
                          List<Long> suggestedDeleteIds, List<DuplicateTransaction> transactions) {
    }

    record DuplicateReport(String month, Long accountId, int duplicateGroupCount, int suggestedDeleteCount,
                           List<DuplicateGroup> groups) {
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
