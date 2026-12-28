package com.healthassistant.medicalexams;

enum ResultFlag {
    UNKNOWN, NORMAL, WARNING, LOW, HIGH, ABNORMAL, CRITICAL_HIGH, CRITICAL_LOW;

    boolean isAbnormal() {
        return this == HIGH || this == LOW || this == ABNORMAL || this == CRITICAL_HIGH || this == CRITICAL_LOW;
    }
}
