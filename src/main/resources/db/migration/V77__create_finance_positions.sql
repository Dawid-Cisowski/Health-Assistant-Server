-- Composition of investment accounts per month. A detail layer only: net worth is still based on balance snapshots.

CREATE TABLE finance_positions (
    id               BIGSERIAL PRIMARY KEY,
    account_id       BIGINT         NOT NULL REFERENCES finance_accounts (id),
    month            VARCHAR(7)     NOT NULL,
    ticker           VARCHAR(30)    NOT NULL,
    instrument_name  VARCHAR(200)   NOT NULL,
    category         VARCHAR(10)    NOT NULL,
    volume           NUMERIC(20, 8) NOT NULL,
    value_pln        NUMERIC(14, 2) NOT NULL,
    current_price    NUMERIC(20, 8),
    open_price       NUMERIC(20, 8),
    net_profit_pln   NUMERIC(14, 2) NOT NULL,
    created_at       TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ    NOT NULL DEFAULT now(),
    version          BIGINT         NOT NULL DEFAULT 0,
    CONSTRAINT uq_finance_positions_account_month_ticker UNIQUE (account_id, month, ticker),
    CONSTRAINT chk_finance_positions_month CHECK (month ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),
    CONSTRAINT chk_finance_positions_volume CHECK (volume > 0),
    CONSTRAINT chk_finance_positions_value CHECK (value_pln >= 0)
);

CREATE INDEX idx_finance_positions_month ON finance_positions (month);
