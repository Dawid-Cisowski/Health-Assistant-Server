-- Composition of investment accounts per month, one row per purchase lot (the same ticker may repeat). A detail layer only: net worth is still based on balance snapshots.

CREATE TABLE finance_positions (
    id               BIGSERIAL PRIMARY KEY,
    account_id       BIGINT         NOT NULL REFERENCES finance_accounts (id),
    month            VARCHAR(7)     NOT NULL,
    ticker           VARCHAR(30)    NOT NULL,
    instrument_name  VARCHAR(200)   NOT NULL,
    category         VARCHAR(10)    NOT NULL,
    position_id      VARCHAR(50),
    open_time        TIMESTAMPTZ,
    volume           NUMERIC(20, 8) NOT NULL,
    value_pln        NUMERIC(14, 2) NOT NULL,
    current_price    NUMERIC(20, 8),
    open_price       NUMERIC(20, 8),
    net_profit_pln   NUMERIC(14, 2) NOT NULL,
    created_at       TIMESTAMPTZ    NOT NULL DEFAULT now(),
    updated_at       TIMESTAMPTZ    NOT NULL DEFAULT now(),
    version          BIGINT         NOT NULL DEFAULT 0,
    -- NULLs are distinct, so any number of lots without a broker id is allowed
    CONSTRAINT uq_finance_positions_account_month_position UNIQUE (account_id, month, position_id),
    CONSTRAINT chk_finance_positions_month CHECK (month ~ '^[0-9]{4}-(0[1-9]|1[0-2])$'),
    CONSTRAINT chk_finance_positions_volume CHECK (volume > 0),
    CONSTRAINT chk_finance_positions_value CHECK (value_pln >= 0)
);

CREATE INDEX idx_finance_positions_month ON finance_positions (month);
