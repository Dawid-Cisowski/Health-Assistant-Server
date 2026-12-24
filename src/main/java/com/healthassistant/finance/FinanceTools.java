package com.healthassistant.finance;

import com.healthassistant.finance.TransactionParser.TransactionInput;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.Supplier;

/**
 * MCP surface of the finance module. Tools whose names start with financeGet or financeList never modify data:
 * the read-only API key relies on that.
 */
@Component
@RequiredArgsConstructor
@Slf4j
class FinanceTools {

    private static final String ACCOUNT_TYPES =
            "BUSINESS, PERSONAL_SPENDING, PERSONAL_SAVINGS, IKE, BROKERAGE, CASH, OTHER";
    private static final String CATEGORIES =
            "expenses: FOOD_AND_DRINKS, TRANSPORT, SHOPPING, ENTERTAINMENT, SUBSCRIPTIONS, HEALTH, HOUSING, UTILITIES, "
                    + "EDUCATION, TRAVEL, BUSINESS, OTHER; income: BUSINESS_INCOME, SALARY, INTEREST, REFUND, OTHER_INCOME";
    private static final String FROM_DATE = "First day, inclusive (YYYY-MM-DD)";
    private static final String TO_DATE = "Last day, inclusive (YYYY-MM-DD)";

    private final FinanceAccountService accountService;
    private final FinanceTransactionService transactionService;

    // ==================== ACCOUNTS ====================

    @Tool(name = "financeRegisterAccount",
          description = "Registers a bank account, investment account, cash wallet or another asset. "
                  + "Never put account numbers in any field. Returns the account with its id.")
    Object registerAccount(
            @ToolParam(description = "Unique display name, e.g. 'mBank firmowe', 'IKE', 'XTB'") String name,
            @ToolParam(description = "One of: " + ACCOUNT_TYPES) String type,
            @ToolParam(required = false, description = "Only PLN is supported (default)") String currency,
            @ToolParam(required = false, description = "Bank or broker name, e.g. 'mBank'") String institution) {
        return run("financeRegisterAccount", () -> accountService.register(name, type, currency, institution));
    }

    @Tool(name = "financeListAccounts",
          description = "Lists registered accounts and assets with their ids, needed by the other finance tools.")
    Object listAccounts(
            @ToolParam(required = false, description = "Also return deactivated accounts (default false)")
            Boolean includeInactive) {
        return run("financeListAccounts",
                () -> new AccountList(accountService.list(Boolean.TRUE.equals(includeInactive))));
    }

    @Tool(name = "financeUpdateAccount",
          description = "Changes the given fields of an account, leaving the others as they are. "
                  + "Set active=false for a closed account: its history stays, but it no longer counts towards "
                  + "net worth after its last recorded balance.")
    Object updateAccount(
            @ToolParam(description = "Account id from financeListAccounts") Long accountId,
            @ToolParam(required = false, description = "New name") String name,
            @ToolParam(required = false, description = "One of: " + ACCOUNT_TYPES) String type,
            @ToolParam(required = false, description = "New institution, empty string clears it") String institution,
            @ToolParam(required = false, description = "false closes the account, true reopens it") Boolean active) {
        return run("financeUpdateAccount", () -> accountService.update(accountId, name, type, institution, active));
    }

    // ==================== TRANSACTIONS ====================

    @Tool(name = "financeImportTransactions",
          description = "Imports up to 500 bank transactions per call; split larger exports into several calls. "
                  + "Safe to repeat: a transaction whose idempotencyKey is already stored is skipped. "
                  + "An invalid item is reported in errors (with its index) and does not stop the others. "
                  + "Items without a category or with OTHER are categorized by the categorization rules. "
                  + "Record transfers between own accounts as TRANSFER: they count neither as expenses nor income. "
                  + "ATM withdrawals are detected from the description and reported as cash, not as expenses.")
    Object importTransactions(
            @ToolParam(description = "Transactions, at most 500") List<ImportItem> transactions) {
        return run("financeImportTransactions", () -> transactionService.importBatch(transactions == null ? null
                : transactions.stream().map(item -> item == null ? null : item.toInput()).toList()));
    }

    @Tool(name = "financeRecordExpense",
          description = "Records a single expense that is not in a bank export, e.g. one paid in cash. "
                  + "Do not use it for card payments: they arrive with the monthly import and would be counted twice.")
    Object recordExpense(
            @ToolParam(description = "Date of the expense (YYYY-MM-DD)") String date,
            @ToolParam(description = "Positive amount in PLN") BigDecimal amount,
            @ToolParam(description = "What it was, without account numbers") String description,
            @ToolParam(required = false, description = "Expense category; when empty, chosen by the rules. Allowed "
                    + CATEGORIES) String category,
            @ToolParam(required = false, description = "Account id from financeListAccounts") Long accountId,
            @ToolParam(required = false, description = "CASH for cash expenses, otherwise MANUAL (default)")
            String source,
            @ToolParam(required = false, description = "Optional key that makes a retry of this call harmless")
            String idempotencyKey) {
        return run("financeRecordExpense", () -> transactionService.recordExpense(date, amount, description, category,
                accountId, source, idempotencyKey));
    }

    @Tool(name = "financeGetTransactions",
          description = "Lists transactions, newest first. All filters are optional and combined with AND. "
                  + "totalMatching tells how many match in total, truncated whether the limit cut the list.")
    Object getTransactions(
            @ToolParam(required = false, description = FROM_DATE) String from,
            @ToolParam(required = false, description = TO_DATE) String to,
            @ToolParam(required = false, description = "Allowed " + CATEGORIES) String category,
            @ToolParam(required = false, description = "Account id from financeListAccounts") Long accountId,
            @ToolParam(required = false, description = "EXPENSE, INCOME or TRANSFER") String kind,
            @ToolParam(required = false, description = "1-500, default 100") Integer limit) {
        return run("financeGetTransactions",
                () -> transactionService.find(from, to, category, accountId, kind, limit));
    }

    /** Failures are logged without exception messages: those may quote amounts or descriptions. */
    private static Object run(String toolName, Supplier<Object> action) {
        try {
            return action.get();
        } catch (FinanceValidationException e) {
            log.info("Finance tool {} rejected invalid input", toolName);
            return new ToolError(e.getMessage());
        } catch (RuntimeException e) {
            var origin = e.getStackTrace().length == 0 ? "unknown" : e.getStackTrace()[0].toString();
            log.error("Finance tool {} failed: {} at {}", toolName, e.getClass().getName(), origin);
            return new ToolError("Internal error, nothing was saved. The call can be repeated.");
        }
    }

    record ToolError(String error) {
    }

    record AccountList(List<FinanceAccountService.AccountView> accounts) {
    }

    record ImportItem(
            @ToolParam(description = "YYYY-MM-DD") String date,
            @ToolParam(description = "Positive number in PLN, e.g. 35.94") Object amount,
            @ToolParam(description = "EXPENSE, INCOME or TRANSFER") String kind,
            @ToolParam(required = false, description = "Must fit the kind; empty for TRANSFER. Allowed " + CATEGORIES)
            String category,
            @ToolParam(description = "Merchant or title, without account numbers") String description,
            @ToolParam(required = false, description = "Account id from financeListAccounts") Long accountId,
            @ToolParam(description = "MBANK_PDF, MBANK_CSV, MANUAL or CASH") String source,
            @ToolParam(description = "Deterministic unique key, e.g. mbank-2026-12-01-35.94-lidl-1")
            String idempotencyKey) {

        TransactionInput toInput() {
            return new TransactionInput(date, amount, kind, category, description, accountId, source, idempotencyKey);
        }
    }
}
