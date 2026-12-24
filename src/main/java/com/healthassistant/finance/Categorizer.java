package com.healthassistant.finance;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Active rules ready for matching. The lowest priority number wins, then the longer (more specific) pattern.
 * Patterns match anywhere in the description, except very short ones (BP, MOL), which must be whole words:
 * otherwise MOL would claim "SMOLEŃSK".
 */
final class Categorizer {

    private static final int MAX_WHOLE_WORD_PATTERN_LENGTH = 3;

    private final List<CompiledRule> rules;

    private Categorizer(List<CompiledRule> rules) {
        this.rules = rules;
    }

    static Categorizer of(Collection<CategorizationRule> rules) {
        return new Categorizer(rules.stream()
                .filter(CategorizationRule::isActive)
                .sorted(Comparator.comparingInt(CategorizationRule::getPriority)
                        .thenComparing(rule -> -rule.getPattern().length())
                        .thenComparing(CategorizationRule::getId))
                .map(rule -> new CompiledRule(matcher(FinanceText.normalize(rule.getPattern())), rule.getCategory()))
                .toList());
    }

    Optional<TransactionCategory> categorize(TransactionKind kind, String description) {
        var normalized = FinanceText.normalize(description);
        return rules.stream()
                .filter(rule -> rule.category().kind() == kind && rule.matches().test(normalized))
                .map(CompiledRule::category)
                .findFirst();
    }

    private static Predicate<String> matcher(String pattern) {
        if (pattern.length() > MAX_WHOLE_WORD_PATTERN_LENGTH) {
            return description -> description.contains(pattern);
        }
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(pattern) + "(?![\\p{L}\\p{N}])").asPredicate();
    }

    private record CompiledRule(Predicate<String> matches, TransactionCategory category) {
    }
}
