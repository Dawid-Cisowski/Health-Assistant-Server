package com.healthassistant.finance;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/** Text rules shared by everything the module stores or matches. */
final class FinanceText {

    private static final String REDACTED = "[numer usunięty]";

    /** Polish NRB (26 digits), optionally with the country prefix and grouped with spaces or hyphens. */
    private static final Pattern BANK_ACCOUNT_NUMBER =
            Pattern.compile("(?<!\\d)(?:\\b[Pp][Ll][ -]?)?\\d{2}(?:[ -]?\\d{4}){6}(?!\\d)");
    private static final Pattern CARD_NUMBER = Pattern.compile("(?<!\\d)\\d{4}(?:[ -]?\\d{4}){3}(?!\\d)");
    private static final Pattern CONTROL_CHARACTERS = Pattern.compile("\\p{Cntrl}+");
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern DIACRITICS = Pattern.compile("\\p{M}+");

    private FinanceText() {
    }

    static String clean(String raw) {
        var singleLine = WHITESPACE.matcher(CONTROL_CHARACTERS.matcher(raw).replaceAll(" ")).replaceAll(" ").strip();
        var withoutAccounts = BANK_ACCOUNT_NUMBER.matcher(singleLine).replaceAll(REDACTED);
        return CARD_NUMBER.matcher(withoutAccounts).replaceAll(REDACTED);
    }

    static boolean containsBankAccountNumber(String text) {
        return BANK_ACCOUNT_NUMBER.matcher(text).find();
    }

    /** Upper case without diacritics, so "Żabka" from a rule matches "ZABKA" from a bank export. */
    static String normalize(String text) {
        var decomposed = Normalizer.normalize(text, Normalizer.Form.NFD);
        var ascii = DIACRITICS.matcher(decomposed).replaceAll("").replace('ł', 'l').replace('Ł', 'L');
        return WHITESPACE.matcher(ascii).replaceAll(" ").strip().toUpperCase(Locale.ROOT);
    }
}
