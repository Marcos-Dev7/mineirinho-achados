-- ============================================================================
-- V1: Schema inicial - Mineirinho Achados (Curadoria & Analytics Afiliados ML)
-- ============================================================================

CREATE TABLE monitored_targets (
    id           BIGSERIAL PRIMARY KEY,
    term         VARCHAR(255)  NOT NULL,
    min_discount NUMERIC(5, 2) NOT NULL DEFAULT 20.00,
    active       BOOLEAN       NOT NULL DEFAULT TRUE,
    created_at   TIMESTAMP WITH TIME ZONE   NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT uk_monitored_targets_term UNIQUE (term),
    CONSTRAINT chk_monitored_targets_min_discount CHECK (min_discount >= 0 AND min_discount <= 99.99)
);

CREATE INDEX idx_monitored_targets_active ON monitored_targets (active);

CREATE TABLE price_history (
    id             BIGSERIAL PRIMARY KEY,
    ml_item_id     VARCHAR(64)    NOT NULL,
    price          NUMERIC(12, 2) NOT NULL,
    original_price NUMERIC(12, 2) NOT NULL,
    recorded_at    TIMESTAMP WITH TIME ZONE    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT chk_price_history_price_positive CHECK (price > 0),
    CONSTRAINT chk_price_history_original_positive CHECK (original_price > 0)
);

CREATE INDEX idx_price_history_ml_item_id ON price_history (ml_item_id);
CREATE INDEX idx_price_history_recorded_at ON price_history (recorded_at);
CREATE INDEX idx_price_history_item_recorded ON price_history (ml_item_id, recorded_at DESC);

CREATE TABLE offers (
    id                        BIGSERIAL PRIMARY KEY,
    ml_item_id                VARCHAR(64)    NOT NULL,
    title_raw                 VARCHAR(500)   NOT NULL,
    title_clean               VARCHAR(120),
    price                     NUMERIC(12, 2) NOT NULL,
    original_price            NUMERIC(12, 2) NOT NULL,
    discount_percent          NUMERIC(5, 2)  NOT NULL DEFAULT 0.00,
    is_full                   BOOLEAN        NOT NULL DEFAULT FALSE,
    image_url                 TEXT,
    permalink                 TEXT           NOT NULL,
    affiliate_url             TEXT,
    slug                      VARCHAR(120),
    status                    VARCHAR(32)    NOT NULL DEFAULT 'PENDING_CURATION',
    telegram_admin_message_id BIGINT,
    created_at                TIMESTAMP WITH TIME ZONE    NOT NULL DEFAULT CURRENT_TIMESTAMP,
    published_at              TIMESTAMP WITH TIME ZONE,
    CONSTRAINT uk_offers_slug UNIQUE (slug),
    CONSTRAINT chk_offers_status CHECK (status IN ('PENDING_CURATION', 'PUBLISHED', 'IGNORED')),
    CONSTRAINT chk_offers_price_positive CHECK (price > 0),
    CONSTRAINT chk_offers_original_positive CHECK (original_price > 0),
    CONSTRAINT chk_offers_discount_range CHECK (discount_percent >= 0 AND discount_percent <= 100)
);

CREATE INDEX idx_offers_ml_item_id ON offers (ml_item_id);
CREATE INDEX idx_offers_slug ON offers (slug);
CREATE INDEX idx_offers_telegram_admin_message_id ON offers (telegram_admin_message_id);
CREATE INDEX idx_offers_status_published_at ON offers (status, published_at DESC);
CREATE INDEX idx_offers_item_status_created ON offers (ml_item_id, status, created_at DESC);

CREATE TABLE click_events (
    id           BIGSERIAL PRIMARY KEY,
    offer_id     BIGINT       NOT NULL,
    source       VARCHAR(64)  NOT NULL DEFAULT 'direct',
    visitor_hash VARCHAR(64)  NOT NULL,
    user_agent   VARCHAR(512),
    clicked_at   TIMESTAMP WITH TIME ZONE  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    CONSTRAINT fk_click_events_offer FOREIGN KEY (offer_id) REFERENCES offers (id) ON DELETE CASCADE
);

CREATE INDEX idx_click_events_offer_id ON click_events (offer_id);
CREATE INDEX idx_click_events_clicked_at ON click_events (clicked_at);
CREATE INDEX idx_click_events_source_clicked ON click_events (source, clicked_at);
