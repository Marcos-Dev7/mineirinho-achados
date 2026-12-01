-- ============================================================================
-- V3: Armazenamento de imagens baixadas do Telegram para Vitrine e Canal
-- ============================================================================

CREATE TABLE media_assets (
    id           VARCHAR(64) PRIMARY KEY,
    content_type VARCHAR(100) NOT NULL,
    data         BYTEA        NOT NULL,
    created_at   TIMESTAMP WITH TIME ZONE NOT NULL DEFAULT CURRENT_TIMESTAMP
);
