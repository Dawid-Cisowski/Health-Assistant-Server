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
    private static final Pattern REDACTED_MARKER =
            Pattern.compile("\\[numer usuni[ęe]ty\\]", Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern LABELED_TRANSACTION_DATE = Pattern.compile(
            "(?i)(?:data\\s+(?:transakcji|operacji|ksi[ęe]gowania)\\s*:?\\s*)"
                    + "(?:(?:19|20)\\d{2}[-./](?:0[1-9]|1[0-2])[-./](?:0[1-9]|[12]\\d|3[01])"
                    + "|(?:0[1-9]|[12]\\d|3[01])[-./](?:0[1-9]|1[0-2])[-./](?:19|20)\\d{2})(?!\\d)");
    private static final Pattern ISO_DATE =
            Pattern.compile("(?<!\\d)(?:19|20)\\d{2}[-./](?:0[1-9]|1[0-2])[-./](?:0[1-9]|[12]\\d|3[01])(?!\\d)");
    private static final Pattern DMY_DATE =
            Pattern.compile("(?<!\\d)(?:0[1-9]|[12]\\d|3[01])[-./](?:0[1-9]|1[0-2])[-./](?:19|20)\\d{2}(?!\\d)");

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

    /**
     * Canonical description form shared by import deduplication and duplicate reporting:
     * upper case, collapsed whitespace, trimmed, without bank/card numbers, redaction markers, or embedded dates.
     */
    static String normalizeForDeduplication(String raw) {
        if (raw == null) {
            return "";
        }
        var singleLine = CONTROL_CHARACTERS.matcher(raw).replaceAll(" ");
        var withoutRedacted = REDACTED_MARKER.matcher(singleLine).replaceAll(" ");
        var withoutAccounts = BANK_ACCOUNT_NUMBER.matcher(withoutRedacted).replaceAll(" ");
        var withoutCards = CARD_NUMBER.matcher(withoutAccounts).replaceAll(" ");
        var withoutLabeledDates = LABELED_TRANSACTION_DATE.matcher(withoutCards).replaceAll(" ");
        var withoutIsoDates = ISO_DATE.matcher(withoutLabeledDates).replaceAll(" ");
        var withoutDates = DMY_DATE.matcher(withoutIsoDates).replaceAll(" ");
        return normalize(withoutDates);
    }
}
