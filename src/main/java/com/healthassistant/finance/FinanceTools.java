package com.healthassistant.finance;

import com.healthassistant.finance.NetWorthService.BalanceInput;
import com.healthassistant.finance.PositionService.PositionInput;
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
 * MCP surface of the finance module. Tools whose names start with financeGet, financeList or financeFind never modify
 * data: the read-only API key relies on that.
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
    private static final String FROM_MONTH = "First month, inclusive (YYYY-MM)";
    private static final String TO_MONTH = "Last month, inclusive (YYYY-MM), at most 120 months in total";

    private final FinanceAccountService accountService;
    private final FinanceTransactionService transactionService;
    private final NetWorthService netWorthService;
    private final PositionService positionService;
    private final MonthlySummaryService summaryService;
    private final CategoryTrendService trendService;
    private final CategorizationService categorizationService;
    private final RecurringPaymentService recurringPaymentService;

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
                  + "Safe to repeat: a transaction whose idempotencyKey is already stored is skipped, and content "
                  + "duplicates matching (accountId, date, amount, kind, normalized description) are also skipped "
                  + "(reported in skippedContentDuplicates) while preserving legitimate repeated payments within a "
                  + "single import when only fewer copies exist in storage. "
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

    @Tool(name = "financeFindDuplicateTransactions",
          description = "Finds groups of duplicate transactions in a month by (accountId, date, amount, kind, "
                  + "normalized description) without modifying any data. Returns only groups with more than one "
                  + "transaction, with suggestedKeepId (oldest) and suggestedDeleteIds (rest).")
    Object findDuplicateTransactions(
            @ToolParam(description = "Month to inspect (YYYY-MM)") String month,
            @ToolParam(required = false, description = "Optional account id from financeListAccounts")
            Long accountId) {
        return run("financeFindDuplicateTransactions", () -> transactionService.findDuplicates(month, accountId));
    }

    @Tool(name = "financeDeleteTransactions",
          description = "Permanently deletes up to 500 transactions by id, e.g. to roll back duplicate imports. "
                  + "Does not touch balance snapshots or investment positions. Missing ids are reported in notFound.")
    Object deleteTransactions(
            @ToolParam(description = "Transaction ids to delete, at most 500") List<Long> transactionIds,
            @ToolParam(description = "Required audit reason for deletion (without account numbers)") String reason) {
        return run("financeDeleteTransactions", () -> transactionService.deleteTransactions(transactionIds, reason));
    }

    // ==================== BALANCES AND NET WORTH ====================

    @Tool(name = "financeRecordMonthlySnapshot",
          description = "Saves the balances of all accounts for one month in a single call and returns the resulting "
                  + "net worth. The month is the one the balances close: statements collected on 1 January belong to "
                  + "December. Repeating the call for the same account and month overwrites the whole entry, "
                  + "including contributions and note. All or nothing: one invalid entry saves none.")
    Object recordMonthlySnapshot(
            @ToolParam(description = "Month the balances belong to (YYYY-MM)") String month,
            @ToolParam(description = "One entry per account") List<BalanceItem> balances) {
        return run("financeRecordMonthlySnapshot", () -> netWorthService.recordMonth(month, balances == null ? null
                : balances.stream().map(item -> item == null ? null : item.toInput()).toList()));
    }

    @Tool(name = "financeGetNetWorth",
          description = "Current net worth from the latest recorded balances: total, breakdown per account, change "
                  + "month over month and since the beginning of the year (amount and percent), investment results.")
    Object getNetWorth() {
        return run("financeGetNetWorth", netWorthService::current);
    }

    @Tool(name = "financeGetNetWorthHistory",
          description = "Net worth month by month for a chart. Months without any recorded balance are omitted.")
    Object getNetWorthHistory(
            @ToolParam(description = FROM_MONTH) String from,
            @ToolParam(description = TO_MONTH) String to) {
        return run("financeGetNetWorthHistory", () -> netWorthService.history(from, to));
    }

    // ==================== INVESTMENT POSITIONS ====================

    @Tool(name = "financeRecordPositions",
          description = "Saves the open positions of one IKE or BROKERAGE account for one month and replaces all "
                  + "positions saved earlier for that account and month, so always send the complete set; repeating "
                  + "an import is safe. Send every purchase lot as a separate entry, as in the partial rows of an XTB "
                  + "export, and leave out the rows that sum them up; the same ticker may repeat. "
                  + "All or nothing: one invalid entry saves none. Positions do not change net worth, which comes "
                  + "from financeRecordMonthlySnapshot.")
    Object recordPositions(
            @ToolParam(description = "IKE or BROKERAGE account id from financeListAccounts") Long accountId,
            @ToolParam(description = "Month the export closes (YYYY-MM)") String month,
            @ToolParam(description = "All open lots, at most 500") List<PositionItem> positions) {
        return run("financeRecordPositions", () -> positionService.record(accountId, month, positions == null ? null
                : positions.stream().map(item -> item == null ? null : item.toInput()).toList()));
    }

    @Tool(name = "financeGetPositions",
          description = "Investment positions per account: every purchase lot in positions, largest first, and "
                  + "totals per ticker in byTicker, with the purchase price averaged by volume (null when the price "
                  + "of any lot is unknown). sharePercent is "
                  + "the share in the value of the account's positions, without cash. cashPln is the account balance "
                  + "recorded for the same month minus the positions, null when no balance was recorded.")
    Object getPositions(
            @ToolParam(required = false, description = "Account id, default: every account with positions")
            Long accountId,
            @ToolParam(required = false, description = "YYYY-MM, default: the latest month saved for each account")
            String month) {
        return run("financeGetPositions", () -> positionService.find(accountId, month));
    }

    @Tool(name = "financeGetPortfolioAllocation",
          description = "Allocation of all IKE and BROKERAGE positions in one month: by ticker, category and account, "
                  + "with value, share and profit. Cash is not included. accountsWithoutPositions lists active "
                  + "investment accounts with nothing saved for that month, so missing from the totals.")
    Object getPortfolioAllocation(
            @ToolParam(required = false, description = "YYYY-MM, default: the latest month with any positions")
            String month) {
        return run("financeGetPortfolioAllocation", () -> positionService.allocation(month));
    }

    // ==================== SUMMARIES ====================

    @Tool(name = "financeGetMonthlySummary",
          description = "Everything needed for a monthly review in one call: expenses and income per category compared "
                  + "with the previous month, 10 largest expenses, cash (withdrawn from ATMs, spent, balance), number "
                  + "of transactions, median daily expenses, account balances and net worth when recorded for that "
                  + "month. Expenses include cash spending but not transfers between own accounts or ATM withdrawals.")
    Object getMonthlySummary(@ToolParam(description = "Month to summarize (YYYY-MM)") String month) {
        return run("financeGetMonthlySummary", () -> summaryService.summarize(month));
    }

    @Tool(name = "financeGetCategoryTrends",
          description = "Monthly totals per category for trend charts. values and totals are aligned with months; "
                  + "months without transactions are 0.")
    Object getCategoryTrends(
            @ToolParam(description = FROM_MONTH) String from,
            @ToolParam(description = TO_MONTH) String to,
            @ToolParam(required = false, description = "EXPENSE (default) or INCOME") String kind) {
        return run("financeGetCategoryTrends", () -> trendService.trends(from, to, kind));
    }

    @Tool(name = "financeGetRecurringPayments",
          description = "Detects payments repeated every month (subscriptions, bills, rent) in the last 13 months: "
                  + "name, amount, typical day of month, last and predicted next payment. Status is UNCERTAIN when the "
                  + "payment expected in the last cycle is missing from the data imported so far (see dataThrough). "
                  + "Needs at least 3 payments; yearly and quarterly payments are not detected.")
    Object getRecurringPayments() {
        return run("financeGetRecurringPayments", recurringPaymentService::find);
    }

    // ==================== CATEGORIZATION ====================

    @Tool(name = "financeListCategorizationRules",
          description = "Lists the rules that categorize transactions by a fragment of their description, "
                  + "in the order they are applied.")
    Object listCategorizationRules() {
        return run("financeListCategorizationRules", () -> new RuleList(categorizationService.list()));
    }

    @Tool(name = "financeAddCategorizationRule",
          description = "Adds a categorization rule. It applies to future imports; call financeRecategorize to apply it "
                  + "to stored transactions.")
    Object addCategorizationRule(
            @ToolParam(description = "Fragment of the description; letter case and Polish diacritics are ignored. "
                    + "Patterns of up to 3 characters match only as whole words") String pattern,
            @ToolParam(description = "Category to assign. Allowed " + CATEGORIES) String category,
            @ToolParam(required = false, description = "Lower number is applied first, 1-10000, default 100")
            Integer priority) {
        return run("financeAddCategorizationRule", () -> categorizationService.add(pattern, category, priority));
    }

    @Tool(name = "financeDeleteCategorizationRule",
          description = "Deletes a categorization rule. Transactions already categorized by it keep their category.")
    Object deleteCategorizationRule(
            @ToolParam(description = "Rule id from financeListCategorizationRules") Long ruleId) {
        return run("financeDeleteCategorizationRule", () -> categorizationService.delete(ruleId));
    }

    @Tool(name = "financeRecategorize",
          description = "Applies the current rules to stored transactions categorized as OTHER or OTHER_INCOME and "
                  + "reports how many were changed. Transactions with any other category are never touched.")
    Object recategorize(
            @ToolParam(required = false, description = FROM_DATE + ", default: all") String from,
            @ToolParam(required = false, description = TO_DATE + ", default: all") String to) {
        return run("financeRecategorize", () -> categorizationService.recategorize(from, to));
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

    record RuleList(List<CategorizationService.RuleView> rules) {
    }

    record BalanceItem(
            @ToolParam(description = "Account id from financeListAccounts") Long accountId,
            @ToolParam(description = "Balance or portfolio value in PLN at the end of the month, negative for debt")
            Object balance,
            @ToolParam(required = false, description = "Net money paid in during the month (negative when withdrawn); "
                    + "for IKE and brokerage accounts it separates investment results from deposits, send 0 when none")
            Object contributions,
            @ToolParam(required = false, description = "Free text without account numbers") String note) {

        BalanceInput toInput() {
            return new BalanceInput(accountId, balance, contributions, note);
        }
    }

    record PositionItem(
            @ToolParam(description = "e.g. NVDA.US, CSPX.UK, ETFBW20TR.PL") String ticker,
            @ToolParam(description = "e.g. Nvidia, Core S&P 500") String instrumentName,
            @ToolParam(description = "STOCK, ETF, ETC, CFD or OTHER") String category,
            @ToolParam(required = false, description = "Broker's id of the lot, unique within the call")
            String positionId,
            @ToolParam(required = false, description = "When the lot was opened, e.g. 2025-01-15 14:30:25; "
                    + "Polish time unless an offset is given") String openTime,
            @ToolParam(description = "Number of units in the lot, may be fractional") Object volume,
            @ToolParam(description = "Current value of the lot in PLN, 0 or more") Object valuePln,
            @ToolParam(required = false, description = "Current unit price in the instrument's currency")
            Object currentPrice,
            @ToolParam(required = false, description = "Purchase price of the lot in the instrument's currency")
            Object openPrice,
            @ToolParam(description = "Profit of the lot in PLN, negative for a loss") Object netProfitPln) {

        PositionInput toInput() {
            return new PositionInput(ticker, instrumentName, category, positionId, openTime, volume, valuePln,
                    currentPrice, openPrice, netProfitPln);
        }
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
