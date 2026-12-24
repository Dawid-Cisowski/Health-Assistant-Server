package com.healthassistant.finance;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
class CategorizationService {

    private static final int MIN_PATTERN_LENGTH = 2;
    private static final int MAX_PATTERN_LENGTH = 100;
    private static final int DEFAULT_PRIORITY = 100;
    private static final int MAX_PRIORITY = 10_000;
    private static final Set<TransactionCategory> UNCATEGORIZED =
            Set.of(TransactionCategory.OTHER, TransactionCategory.OTHER_INCOME);
    private static final LocalDate BEGINNING = LocalDate.of(2000, 1, 1);
    private static final LocalDate END = LocalDate.of(9999, 12, 31);

    private final CategorizationRuleRepository rules;
    private final FinanceTransactionRepository transactions;

    @Transactional(readOnly = true)
    List<RuleView> list() {
        return rules.findAllByOrderByPriorityAscIdAsc().stream().map(RuleView::of).toList();
    }

    @Transactional
    RuleView add(String rawPattern, String rawCategory, Integer rawPriority) {
        var pattern = FinanceInput.text("pattern", rawPattern, MAX_PATTERN_LENGTH);
        var normalized = FinanceText.normalize(pattern);
        if (normalized.chars().filter(Character::isLetterOrDigit).count() < MIN_PATTERN_LENGTH) {
            throw new FinanceValidationException("pattern must contain at least 2 letters or digits");
        }
        var category = FinanceInput.enumValue(TransactionCategory.class, "category", rawCategory);
        if (category.isUncategorized()) {
            throw new FinanceValidationException(category + " means 'not categorized' and cannot be set by a rule");
        }
        var priority = rawPriority == null ? DEFAULT_PRIORITY : rawPriority;
        if (priority < 1 || priority > MAX_PRIORITY) {
            throw new FinanceValidationException("priority must be between 1 and " + MAX_PRIORITY);
        }
        rules.findAll().stream()
                .filter(rule -> FinanceText.normalize(rule.getPattern()).equals(normalized))
                .findFirst()
                .ifPresent(rule -> {
                    throw new FinanceValidationException("Rule " + rule.getId() + " already has this pattern ("
                            + rule.getCategory() + "), delete it first to change it");
                });
        return RuleView.of(rules.saveAndFlush(CategorizationRule.create(pattern, category, priority)));
    }

    @Transactional
    DeletedRule delete(Long ruleId) {
        if (ruleId == null) {
            throw new FinanceValidationException("ruleId is required");
        }
        var rule = rules.findById(ruleId).orElseThrow(() -> new FinanceValidationException(
                "Rule " + ruleId + " does not exist, see financeListCategorizationRules"));
        rules.delete(rule);
        return new DeletedRule(RuleView.of(rule));
    }

    /** Touches only transactions nobody has categorized yet, so manual choices are never overwritten. */
    @Transactional
    RecategorizationReport recategorize(String from, String to) {
        var fromDate = Objects.requireNonNullElse(FinanceInput.optionalDate("from", from), BEGINNING);
        var toDate = Objects.requireNonNullElse(FinanceInput.optionalDate("to", to), END);
        if (fromDate.isAfter(toDate)) {
            throw new FinanceValidationException("from cannot be after to");
        }
        var categorizer = Categorizer.of(rules.findAll());
        var candidates = transactions.findByCategoryInAndAtmWithdrawalFalseAndDateBetween(
                UNCATEGORIZED, fromDate, toDate);
        var changed = candidates.stream()
                .filter(transaction -> categorizer.categorize(transaction.getKind(), transaction.getDescription())
                        .filter(category -> category != transaction.getCategory())
                        .map(category -> {
                            transaction.recategorize(category);
                            return true;
                        })
                        .orElse(false))
                .toList();
        log.info("Finance recategorization: examined={}, changed={}", candidates.size(), changed.size());
        return new RecategorizationReport(candidates.size(), changed.size(), candidates.size() - changed.size(),
                changed.stream().collect(Collectors.groupingBy(FinanceTransaction::getCategory, TreeMap::new,
                        Collectors.counting())));
    }

    record RuleView(Long id, String pattern, TransactionCategory category, int priority, boolean active) {

        static RuleView of(CategorizationRule rule) {
            return new RuleView(rule.getId(), rule.getPattern(), rule.getCategory(), rule.getPriority(),
                    rule.isActive());
        }
    }

    record DeletedRule(RuleView deleted) {
    }

    record RecategorizationReport(int examined, int changed, int stillUncategorized,
                                  Map<TransactionCategory, Long> changedByCategory) {
    }
}
