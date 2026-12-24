package com.healthassistant.finance;

import com.healthassistant.finance.RecurringPaymentDetector.Payment;
import com.healthassistant.finance.RecurringPaymentDetector.RecurringPayment;
import com.healthassistant.finance.RecurringPaymentDetector.Status;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

@Service
@RequiredArgsConstructor
class RecurringPaymentService {

    private static final int HISTORY_MONTHS = 13;

    private final FinanceTransactionRepository transactions;

    /**
     * Status is judged against the last imported bank transaction, not today's date: exports arrive once a month and
     * by its end every subscription would otherwise look cancelled.
     */
    @Transactional(readOnly = true)
    RecurringPayments find() {
        return transactions.findLastDateFrom(TransactionSource.BANK_EXPORTS)
                .or(() -> transactions.findLastDateFrom(Set.of(TransactionSource.values())))
                .map(this::detect)
                .orElseGet(() -> new RecurringPayments(null, FinanceInput.CURRENCY, Money.ZERO, List.of()));
    }

    private RecurringPayments detect(LocalDate dataThrough) {
        var history = transactions.findByKindAndAtmWithdrawalFalseAndDateGreaterThanEqual(
                TransactionKind.EXPENSE, dataThrough.minusMonths(HISTORY_MONTHS));
        var payments = RecurringPaymentDetector.detect(history.stream()
                .map(transaction -> new Payment(transaction.getDate(), transaction.getAmount(),
                        transaction.getDescription(), transaction.getCategory()))
                .toList(), dataThrough);
        var activeTotal = Money.sum(payments.stream()
                .filter(payment -> payment.status() == Status.ACTIVE)
                .map(RecurringPayment::amount));
        return new RecurringPayments(dataThrough.toString(), FinanceInput.CURRENCY, activeTotal, payments);
    }

    record RecurringPayments(String dataThrough, String currency, BigDecimal activeMonthlyTotal,
                             List<RecurringPayment> payments) {
    }
}
