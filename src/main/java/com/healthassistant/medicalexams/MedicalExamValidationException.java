package com.healthassistant.medicalexams;

class MedicalExamValidationException extends RuntimeException {

    MedicalExamValidationException(String message) {
        super(message);
    }

    MedicalExamValidationException(String message, Throwable cause) {
        super(message, cause);
    }
}
