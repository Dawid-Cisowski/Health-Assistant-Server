package com.healthassistant.finance;

/** Invalid tool input. The message is written for the calling agent and is returned to it verbatim. */
class FinanceValidationException extends RuntimeException {

    FinanceValidationException(String message) {
        super(message);
    }

    FinanceValidationException(String message, Throwable cause) {
        super(message, cause);
    }
}
