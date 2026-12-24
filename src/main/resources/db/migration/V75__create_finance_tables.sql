-- Finance module (separate bounded context, no references to health tables)

CREATE TABLE finance_accounts (
    id           BIGSERIAL PRIMARY KEY,
    name         VARCHAR(100) NOT NULL,
    type         VARCHAR(30)  NOT NULL,
    currency     VARCHAR(3)   NOT NULL DEFAULT 'PLN',
    institution  VARCHAR(100),
    active       BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version      BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT chk_finance_accounts_currency CHECK (currency = 'PLN')
);

CREATE UNIQUE INDEX uq_finance_accounts_name ON finance_accounts (LOWER(name));

CREATE TABLE finance_transactions (
    id               BIGSERIAL PRIMARY KEY,
    date             DATE           NOT NULL,
    amount           NUMERIC(14, 2) NOT NULL,
    kind             VARCHAR(20)    NOT NULL,
    category         VARCHAR(30),
    description      VARCHAR(500)   NOT NULL,
    account_id       BIGINT REFERENCES finance_accounts (id),
    source           VARCHAR(20)    NOT NULL,
    idempotency_key  VARCHAR(255)   NOT NULL,
    atm_withdrawal   BOOLEAN        NOT NULL DEFAULT FALSE,
    created_at       TIMESTAMPTZ    NOT NULL DEFAULT now(),
    version          BIGINT         NOT NULL DEFAULT 0,
    CONSTRAINT uq_finance_transactions_idempotency_key UNIQUE (idempotency_key),
    CONSTRAINT chk_finance_transactions_amount CHECK (amount > 0),
    CONSTRAINT chk_finance_transactions_category CHECK ((kind = 'TRANSFER') = (category IS NULL))
);

COMMENT ON COLUMN finance_transactions.atm_withdrawal IS
    'Money moved from a bank account to cash: reported separately, never counted as an expense';

CREATE INDEX idx_finance_transactions_date ON finance_transactions (date);
CREATE INDEX idx_finance_transactions_category_date ON finance_transactions (category, date);
CREATE INDEX idx_finance_transactions_account_date ON finance_transactions (account_id, date);

CREATE TABLE finance_balance_snapshots (
    id             BIGSERIAL PRIMARY KEY,
    account_id     BIGINT         NOT NULL REFERENCES finance_accounts (id),
    month          VARCHAR(7)     NOT NULL,
    balance        NUMERIC(14, 2) NOT NULL,
    contributions  NUMERIC(14, 2),
    note           VARCHAR(500),
    created_at     TIMESTAMPTZ    NOT NULL DEFAULT now(),
    version        BIGINT         NOT NULL DEFAULT 0,
    CONSTRAINT uq_finance_balance_snapshots_account_month UNIQUE (account_id, month),
    CONSTRAINT chk_finance_balance_snapshots_month CHECK (month ~ '^[0-9]{4}-(0[1-9]|1[0-2])$')
);

CREATE INDEX idx_finance_balance_snapshots_month ON finance_balance_snapshots (month);

CREATE TABLE finance_categorization_rules (
    id          BIGSERIAL PRIMARY KEY,
    pattern     VARCHAR(100) NOT NULL,
    category    VARCHAR(30)  NOT NULL,
    priority    INTEGER      NOT NULL DEFAULT 100,
    active      BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT now(),
    version     BIGINT       NOT NULL DEFAULT 0
);

CREATE UNIQUE INDEX uq_finance_categorization_rules_pattern ON finance_categorization_rules (LOWER(pattern));
