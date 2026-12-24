package com.healthassistant.finance;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@RequiredArgsConstructor
class FinanceAccountService {

    private static final int MAX_NAME_LENGTH = 100;

    private final FinanceAccountRepository accounts;

    @Transactional
    AccountView register(String name, String type, String currency, String institution) {
        var accountName = FinanceInput.text("name", name, MAX_NAME_LENGTH);
        var accountType = FinanceInput.enumValue(AccountType.class, "type", type);
        requirePln(currency);
        requireFreeName(accountName, null);
        return AccountView.of(accounts.saveAndFlush(FinanceAccount.open(accountName, accountType,
                FinanceInput.optionalText("institution", institution, MAX_NAME_LENGTH))));
    }

    @Transactional(readOnly = true)
    List<AccountView> list(boolean includeInactive) {
        return accounts.findAllByOrderByIdAsc().stream()
                .filter(account -> includeInactive || account.isActive())
                .map(AccountView::of)
                .toList();
    }

    @Transactional
    AccountView update(Long accountId, String name, String type, String institution, Boolean active) {
        if (accountId == null) {
            throw new FinanceValidationException("accountId is required");
        }
        if (FinanceInput.isBlank(name) && FinanceInput.isBlank(type) && institution == null && active == null) {
            throw new FinanceValidationException("Nothing to update: provide name, type, institution or active");
        }
        var account = accounts.findById(accountId).orElseThrow(() -> unknownAccount(accountId));
        Optional.ofNullable(FinanceInput.optionalText("name", name, MAX_NAME_LENGTH)).ifPresent(newName -> {
            requireFreeName(newName, accountId);
            account.rename(newName);
        });
        Optional.ofNullable(FinanceInput.optionalEnum(AccountType.class, "type", type)).ifPresent(account::reclassify);
        if (institution != null) {
            account.moveToInstitution(FinanceInput.optionalText("institution", institution, MAX_NAME_LENGTH));
        }
        if (Boolean.TRUE.equals(active)) {
            account.activate();
        } else if (Boolean.FALSE.equals(active)) {
            account.deactivate();
        }
        return AccountView.of(accounts.saveAndFlush(account));
    }

    static FinanceValidationException unknownAccount(Long accountId) {
        return new FinanceValidationException("Account " + accountId + " does not exist, see financeListAccounts");
    }

    private void requireFreeName(String name, Long ownId) {
        accounts.findByNameIgnoreCase(name)
                .filter(existing -> !existing.getId().equals(ownId))
                .ifPresent(existing -> {
                    throw new FinanceValidationException("Account '" + name + "' already exists with id "
                            + existing.getId());
                });
    }

    private static void requirePln(String currency) {
        if (!FinanceInput.isBlank(currency) && !FinanceInput.CURRENCY.equalsIgnoreCase(currency.strip())) {
            throw new FinanceValidationException(
                    "Only PLN accounts are supported: register the account in PLN and record balances converted to PLN");
        }
    }

    record AccountView(Long id, String name, AccountType type, String currency, String institution, boolean active) {

        static AccountView of(FinanceAccount account) {
            return new AccountView(account.getId(), account.getName(), account.getType(), account.getCurrency(),
                    account.getInstitution(), account.isActive());
        }
    }
}
