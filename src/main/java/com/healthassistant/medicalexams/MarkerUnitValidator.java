package com.healthassistant.medicalexams;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Pure domain validator for marker codes, canonical unit conversion, and physiological plausibility bounds.
 */
final class MarkerUnitValidator {

    private static final String CUSTOM_MARKER_PREFIX = "OTHER_";

    private MarkerUnitValidator() {
    }

    static void validateCustomMarkerCode(String markerCode) {
        if (markerCode == null
                || !markerCode.startsWith(CUSTOM_MARKER_PREFIX)
                || markerCode.length() <= CUSTOM_MARKER_PREFIX.length()
                || markerCode.substring(CUSTOM_MARKER_PREFIX.length()).isBlank()) {
            throw new MedicalExamValidationException(
                    "Unknown markerCode '" + markerCode + "'. Use a code from the marker dictionary "
                            + "or prefix custom markers with 'OTHER_<name>'");
        }
    }

    static UnitResolution resolveUnit(MarkerDefinition markerDef, String rawUnit, BigDecimal valueNumeric) {
        var standardUnit = markerDef.getStandardUnit();
        if (valueNumeric == null || standardUnit == null || standardUnit.isBlank()) {
            var effectiveUnit = rawUnit != null && !rawUnit.isBlank() ? rawUnit.strip() : standardUnit;
            return new UnitResolution(effectiveUnit, effectiveUnit, null, false);
        }

        if (rawUnit == null || rawUnit.isBlank()) {
            return new UnitResolution(standardUnit, standardUnit, null, false);
        }

        var trimmedRaw = rawUnit.strip();
        var normalizedRaw = normalizeUnit(trimmedRaw);
        var normalizedStandard = normalizeUnit(standardUnit);

        if (normalizedRaw.equals(normalizedStandard)) {
            return new UnitResolution(standardUnit, trimmedRaw, null, false);
        }

        var conversions = markerDef.getUnitConversions();
        if (conversions != null && !conversions.isEmpty()) {
            var factor = findConversionFactor(conversions, normalizedRaw);
            if (factor != null) {
                boolean applied = Math.abs(factor - 1.0) > 1e-9;
                return new UnitResolution(standardUnit, trimmedRaw, BigDecimal.valueOf(factor), applied);
            }
        }

        var supported = supportedUnitsDescription(standardUnit, conversions);
        throw new MedicalExamValidationException(
                "Unsupported unit '" + trimmedRaw + "' for marker '" + markerDef.getCode()
                        + "'. Canonical unit is '" + standardUnit + "'; supported units: " + supported);
    }

    static void validatePlausibility(MarkerDefinition markerDef, BigDecimal canonicalValue) {
        if (canonicalValue == null) {
            return;
        }
        var min = markerDef.getPlausibleMin();
        var max = markerDef.getPlausibleMax();
        boolean belowMin = min != null && canonicalValue.compareTo(min) < 0;
        boolean aboveMax = max != null && canonicalValue.compareTo(max) > 0;
        if (belowMin || aboveMax) {
            var unitSuffix = markerDef.getStandardUnit() != null ? " " + markerDef.getStandardUnit() : "";
            var rangeStr = (min != null ? min.stripTrailingZeros().toPlainString() : "-inf")
                    + " to "
                    + (max != null ? max.stripTrailingZeros().toPlainString() : "+inf")
                    + unitSuffix;
            throw new MedicalExamValidationException(
                    "Value " + canonicalValue.stripTrailingZeros().toPlainString() + unitSuffix
                            + " for marker '" + markerDef.getCode()
                            + "' is outside physiological plausibility range [" + rangeStr
                            + "]. Verify parsing and units.");
        }
    }

    static String normalizeUnit(String unit) {
        if (unit == null) {
            return "";
        }
        return unit.strip()
                .replace('\u00B5', 'u') // MICRO SIGN µ
                .replace('\u03BC', 'u') // GREEK SMALL LETTER MU μ
                .replaceAll("\\s+", "")
                .toLowerCase(Locale.ROOT);
    }

    private static Double findConversionFactor(Map<String, Double> conversions, String normalizedSourceUnit) {
        return conversions.entrySet().stream()
                .filter(entry -> normalizeUnit(entry.getKey()).equals(normalizedSourceUnit))
                .map(Map.Entry::getValue)
                .findFirst()
                .orElse(null);
    }

    private static String supportedUnitsDescription(String standardUnit, Map<String, Double> conversions) {
        if (conversions == null || conversions.isEmpty()) {
            return standardUnit;
        }
        List<String> keys = conversions.keySet().stream().sorted().toList();
        return standardUnit + ", " + String.join(", ", keys);
    }

    record UnitResolution(
            String canonicalUnit,
            String originalUnit,
            BigDecimal conversionFactor,
            boolean conversionApplied
    ) {
    }
}
