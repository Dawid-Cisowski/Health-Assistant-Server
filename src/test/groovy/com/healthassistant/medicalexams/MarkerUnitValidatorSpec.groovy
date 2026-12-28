package com.healthassistant.medicalexams

import spock.lang.Specification
import spock.lang.Title

import java.math.BigDecimal

@Title("MarkerUnitValidator - canonical unit conversion, plausibility bounds, and custom marker enforcement")
class MarkerUnitValidatorSpec extends Specification {

    private static MarkerDefinition marker(String code, String standardUnit, Map<String, Double> conversions,
                                           BigDecimal min, BigDecimal max) {
        def md = new MarkerDefinition()
        md.@code = code
        md.@namePl = code
        md.@category = "LAB"
        md.@standardUnit = standardUnit
        md.@unitConversions = conversions
        md.@plausibleMin = min
        md.@plausibleMax = max
        return md
    }

    def "accepts canonical unit case-insensitively and normalizes micro sign"() {
        given:
        def creat = marker("CREAT", "µmol/L", ["mg/dl": 88.4d], 10.0, 3000.0)

        when:
        def res = MarkerUnitValidator.resolveUnit(creat, "umol/l", new BigDecimal("80"))

        then:
        res.canonicalUnit() == "µmol/L"
        res.originalUnit() == "umol/l"
        !res.conversionApplied()
    }

    def "resolves conversion factor from marker dictionary and flags conversionApplied=true"() {
        given:
        def chol = marker("CHOL", "mg/dL", ["mmol/l": 38.67d], 40.0, 1000.0)

        when:
        def res = MarkerUnitValidator.resolveUnit(chol, "mmol/L", new BigDecimal("5.0"))

        then:
        res.canonicalUnit() == "mg/dL"
        res.originalUnit() == "mmol/L"
        res.conversionApplied()
        res.conversionFactor() == new BigDecimal("38.67")
    }

    def "treats 1:1 equivalent lab unit alias as conversionApplied=false"() {
        given:
        def wbc = marker("WBC", "tys/ul", ["10^3/µl": 1.0d, "g/l": 1.0d], 0.1, 500.0)

        when:
        def res = MarkerUnitValidator.resolveUnit(wbc, "10^3/µL", new BigDecimal("6.5"))

        then:
        res.canonicalUnit() == "tys/ul"
        res.originalUnit() == "10^3/µL"
        !res.conversionApplied()
    }

    def "rejects unsupported unit with clear message naming canonical and supported units"() {
        given:
        def chol = marker("CHOL", "mg/dL", ["mmol/l": 38.67d], 40.0, 1000.0)

        when:
        MarkerUnitValidator.resolveUnit(chol, "g/L", new BigDecimal("2.0"))

        then:
        def ex = thrown(MedicalExamValidationException)
        ex.message.contains("Unsupported unit 'g/L'")
        ex.message.contains("CHOL")
        ex.message.contains("mg/dL")
        ex.message.contains("mmol/l")
    }

    def "validatePlausibility accepts values within bounds and rejects values outside bounds"() {
        given:
        def hgb = marker("HGB", "g/dl", ["g/l": 0.1d], 3.0, 25.0)

        expect:
        MarkerUnitValidator.validatePlausibility(hgb, new BigDecimal("3.0"))
        MarkerUnitValidator.validatePlausibility(hgb, new BigDecimal("14.5"))
        MarkerUnitValidator.validatePlausibility(hgb, new BigDecimal("25.0"))

        when: "value is implausibly low"
        MarkerUnitValidator.validatePlausibility(hgb, new BigDecimal("2.5"))

        then:
        def lowEx = thrown(MedicalExamValidationException)
        lowEx.message.contains("HGB")
        lowEx.message.contains("plausibility")

        when: "value is implausibly high (e.g. g/L mistakenly sent as g/dl)"
        MarkerUnitValidator.validatePlausibility(hgb, new BigDecimal("145.0"))

        then:
        def highEx = thrown(MedicalExamValidationException)
        highEx.message.contains("HGB")
    }

    def "validateCustomMarkerCode allows OTHER_<name> and rejects unknown codes without prefix"() {
        expect:
        MarkerUnitValidator.validateCustomMarkerCode("OTHER_CALPROTECTIN_CUSTOM")

        when:
        MarkerUnitValidator.validateCustomMarkerCode(badCode)

        then:
        def ex = thrown(MedicalExamValidationException)
        ex.message.contains("OTHER_")

        where:
        badCode << ["UNKNOWN_MARKER", "OTHER_", "OTHER_   ", ""]
    }
}
