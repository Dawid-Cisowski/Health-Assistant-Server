package com.healthassistant.finance;

import java.time.LocalDate;
import java.util.Set;

/** Turns one raw tool record into a {@link NewTransaction}, applying the category and privacy rules. */
record TransactionParser(LocalDate today, Set<Long> knownAccountIds, Categorizer categorizer) {

    private static final int MAX_DESCRIPTION_LENGTH = 500;
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 255;

    NewTransaction parse(TransactionInput input) {
        if (input == null) {
            throw new FinanceValidationException("Transaction is empty");
        }
        var kind = FinanceInput.enumValue(TransactionKind.class, "kind", input.kind());
        var description = FinanceInput.text("description", input.description(), MAX_DESCRIPTION_LENGTH);
        return new NewTransaction(
                FinanceInput.pastOrPresentDate("date", input.date(), today),
                FinanceInput.positiveMoney("amount", input.amount()),
                kind,
                resolveCategory(kind, input.category(), description),
                description,
                knownAccount(input.accountId()),
                FinanceInput.enumValue(TransactionSource.class, "source", input.source()),
                idempotencyKey(input.idempotencyKey()));
    }

    private TransactionCategory resolveCategory(TransactionKind kind, String rawCategory, String description) {
        var requested = FinanceInput.optionalEnum(TransactionCategory.class, "category", rawCategory);
        if (requested == null || requested.isUncategorized()) {
            return categorizer.categorize(kind, description).orElse(TransactionCategory.fallbackFor(kind));
        }
        if (requested.kind() != kind) {
            throw new FinanceValidationException(kind == TransactionKind.TRANSFER
                    ? "TRANSFER has no category, leave it empty"
                    : "Category " + requested + " does not fit kind " + kind + ", allowed: "
                            + TransactionCategory.of(kind));
        }
        return requested;
    }

    private Long knownAccount(Long accountId) {
        if (accountId != null && !knownAccountIds.contains(accountId)) {
            throw FinanceAccountService.unknownAccount(accountId);
        }
        return accountId;
    }

    /** The key must stay exactly as sent, otherwise a repeated import would no longer be recognised. */
    private static String idempotencyKey(String raw) {
        if (FinanceInput.isBlank(raw)) {
            throw new FinanceValidationException("idempotencyKey is required");
        }
        if (raw.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw new FinanceValidationException("idempotencyKey is too long (max " + MAX_IDEMPOTENCY_KEY_LENGTH
                    + " characters)");
        }
        if (raw.chars().anyMatch(Character::isISOControl)) {
            throw new FinanceValidationException("idempotencyKey contains control characters");
        }
        if (FinanceText.containsBankAccountNumber(raw)) {
            throw new FinanceValidationException("idempotencyKey contains a bank account number, remove it");
        }
        return raw;
    }

    record TransactionInput(String date, Object amount, String kind, String category, String description,
                            Long accountId, String source, String idempotencyKey) {
    }
}
