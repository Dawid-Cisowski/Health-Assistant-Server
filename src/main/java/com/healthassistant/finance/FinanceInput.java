package com.healthassistant.finance;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.YearMonth;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.Arrays;
import java.util.Locale;
import java.util.regex.Pattern;

/** Parses raw tool arguments, turning anything unusable into a readable {@link FinanceValidationException}. */
final class FinanceInput {

    static final String CURRENCY = "PLN";

    private static final BigDecimal MAX_AMOUNT = new BigDecimal("999999999.99");
    private static final int MONEY_SCALE = 2;
    private static final int QUANTITY_SCALE = 8;
    private static final int MAX_NUMBER_LENGTH = 30;
    private static final LocalDate MIN_DATE = LocalDate.of(2000, 1, 1);
    private static final DateTimeFormatter DATE_TIME =
            DateTimeFormatter.ofPattern("uuuu-MM-dd[['T'][ ]HH:mm[:ss[.SSSSSSSSS][.SSSSSS][.SSS]][XXX]]")
                    .withResolverStyle(ResolverStyle.STRICT);
    private static final Pattern MONTH_FORMAT = Pattern.compile("\\d{4}-\\d{2}");

    private FinanceInput() {
    }

    static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    static String text(String field, String value, int maxLength) {
        if (isBlank(value)) {
            throw new FinanceValidationException(field + " is required");
        }
        var cleaned = FinanceText.clean(value);
        if (cleaned.isEmpty()) {
            throw new FinanceValidationException(field + " is required");
        }
        if (cleaned.length() > maxLength) {
            throw new FinanceValidationException(field + " is too long (max " + maxLength + " characters)");
        }
        return cleaned;
    }

    static String optionalText(String field, String value, int maxLength) {
        return isBlank(value) ? null : text(field, value, maxLength);
    }

    static LocalDate date(String field, String value) {
        if (isBlank(value)) {
            throw new FinanceValidationException(field + " is required (YYYY-MM-DD)");
        }
        try {
            var date = LocalDate.parse(value.strip());
            if (date.isBefore(MIN_DATE) || date.getYear() > 9999) {
                throw new FinanceValidationException(field + " is out of range, earliest accepted date is " + MIN_DATE);
            }
            return date;
        } catch (DateTimeParseException e) {
            throw new FinanceValidationException(
                    invalidMessage(field, value, "expected a date in YYYY-MM-DD format"), e);
        }
    }

    static LocalDate optionalDate(String field, String value) {
        return isBlank(value) ? null : date(field, value);
    }

    static LocalDate pastOrPresentDate(String field, String value, LocalDate today) {
        var date = date(field, value);
        if (date.isAfter(today)) {
            throw new FinanceValidationException(field + " cannot be in the future (today is " + today + ")");
        }
        return date;
    }

    /** Broker exports give local time without an offset, so that is read as time in the given zone. */
    static Instant optionalPastTime(String field, String value, Clock clock) {
        if (isBlank(value)) {
            return null;
        }
        try {
            var parsed = DATE_TIME.parseBest(value.strip(), OffsetDateTime::from, LocalDateTime::from, LocalDate::from);
            var instant = switch (parsed) {
                case OffsetDateTime dateTime -> dateTime.toInstant();
                case LocalDateTime dateTime -> dateTime.atZone(clock.getZone()).toInstant();
                case LocalDate date -> date.atStartOfDay(clock.getZone()).toInstant();
                default -> throw new IllegalStateException("Unexpected temporal type");
            };
            if (instant.isBefore(MIN_DATE.atStartOfDay(clock.getZone()).toInstant())) {
                throw new FinanceValidationException(field + " is out of range, earliest accepted date is " + MIN_DATE);
            }
            if (instant.isAfter(clock.instant())) {
                throw new FinanceValidationException(field + " cannot be in the future");
            }
            return instant;
        } catch (DateTimeParseException e) {
            throw new FinanceValidationException(
                    invalidMessage(field, value, "expected YYYY-MM-DD HH:MM:SS, ISO-8601 or YYYY-MM-DD"), e);
        }
    }

    static YearMonth month(String field, String value) {
        if (isBlank(value)) {
            throw new FinanceValidationException(field + " is required (YYYY-MM)");
        }
        if (!MONTH_FORMAT.matcher(value.strip()).matches()) {
            throw invalid(field, value, "expected a month in YYYY-MM format");
        }
        try {
            var month = YearMonth.parse(value.strip());
            if (month.isBefore(YearMonth.from(MIN_DATE))) {
                throw new FinanceValidationException(field + " is out of range, earliest accepted month is "
                        + YearMonth.from(MIN_DATE));
            }
            return month;
        } catch (DateTimeParseException e) {
            throw new FinanceValidationException(
                    invalidMessage(field, value, "expected a month in YYYY-MM format"), e);
        }
    }

    static YearMonth pastOrPresentMonth(String field, String value, LocalDate today) {
        var month = month(field, value);
        if (month.isAfter(YearMonth.from(today))) {
            throw new FinanceValidationException(field + " cannot be in the future");
        }
        return month;
    }

    static <E extends Enum<E>> E enumValue(Class<E> type, String field, String value) {
        if (isBlank(value)) {
            throw new FinanceValidationException(field + " is required, one of: " + allowed(type));
        }
        var candidate = value.strip().toUpperCase(Locale.ROOT);
        return Arrays.stream(type.getEnumConstants())
                .filter(constant -> constant.name().equals(candidate))
                .findFirst()
                .orElseThrow(() -> invalid(field, value, "allowed values: " + allowed(type)));
    }

    static <E extends Enum<E>> E optionalEnum(Class<E> type, String field, String value) {
        return isBlank(value) ? null : enumValue(type, field, value);
    }

    /** Accepts a JSON number or a numeric string: one malformed amount must not reject a whole import batch. */
    static BigDecimal money(String field, Object value) {
        var amount = number(field, value);
        if (amount.signum() != 0 && amount.stripTrailingZeros().scale() > MONEY_SCALE) {
            throw new FinanceValidationException(field + " can have at most 2 decimal places");
        }
        return amount.setScale(MONEY_SCALE, RoundingMode.HALF_UP);
    }

    /** Units or unit prices, rounded to 8 decimals: averaged prices rarely have a finite expansion. */
    static BigDecimal positiveQuantity(String field, Object value) {
        var quantity = number(field, value);
        // the scale check also keeps "1e-999999999" from being expanded into a billion digits
        if (quantity.signum() <= 0 || quantity.scale() > MAX_NUMBER_LENGTH
                || quantity.setScale(QUANTITY_SCALE, RoundingMode.HALF_UP).signum() == 0) {
            throw new FinanceValidationException(field + " must be positive");
        }
        return quantity.setScale(QUANTITY_SCALE, RoundingMode.HALF_UP);
    }

    private static BigDecimal number(String field, Object value) {
        var text = value == null ? "" : value.toString().strip();
        if (text.isEmpty()) {
            throw new FinanceValidationException(field + " is required");
        }
        if (text.length() > MAX_NUMBER_LENGTH) {
            throw new FinanceValidationException(field + " is not a valid number");
        }
        try {
            var number = new BigDecimal(text);
            if (number.abs().compareTo(MAX_AMOUNT) > 0) {
                throw new FinanceValidationException(field + " is too large (max " + MAX_AMOUNT.toPlainString() + ")");
            }
            return number;
        } catch (NumberFormatException e) {
            throw new FinanceValidationException(
                    invalidMessage(field, text, "expected a number, e.g. 35.94"), e);
        }
    }

    static BigDecimal positiveMoney(String field, Object value) {
        var amount = money(field, value);
        if (amount.signum() <= 0) {
            throw new FinanceValidationException(field + " must be positive; use kind to tell expenses from income");
        }
        return amount;
    }

    private static FinanceValidationException invalid(String field, String value, String expectation) {
        return new FinanceValidationException(invalidMessage(field, value, expectation));
    }

    private static String invalidMessage(String field, String value, String expectation) {
        var cleaned = FinanceText.clean(value);
        var shown = cleaned.length() > MAX_NUMBER_LENGTH ? cleaned.substring(0, MAX_NUMBER_LENGTH) + "..." : cleaned;
        return "Invalid " + field + " '" + shown + "': " + expectation;
    }

    private static <E extends Enum<E>> String allowed(Class<E> type) {
        return String.join(", ", Arrays.stream(type.getEnumConstants()).map(Enum::name).toList());
    }
}
