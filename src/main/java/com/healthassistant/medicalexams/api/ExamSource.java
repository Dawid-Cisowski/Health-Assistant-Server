package com.healthassistant.medicalexams.api;

import java.util.Arrays;
import java.util.Locale;
import java.util.Optional;

public enum ExamSource {
    MCP_IMPORT,
    UI_AI_PARSE,
    MANUAL,
    DEVICE_SYNC,
    LAB_XML,
    UNKNOWN;

    public static Optional<ExamSource> parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        var normalized = raw.strip().toUpperCase(Locale.ROOT);
        if ("AI_IMPORT".equals(normalized)) {
            return Optional.of(UI_AI_PARSE);
        }
        if ("CDA_IMPORT".equals(normalized)) {
            return Optional.of(LAB_XML);
        }
        return Arrays.stream(values())
                .filter(value -> value.name().equals(normalized))
                .findFirst();
    }
}
