-- ============================================================================
-- V2: Seed inicial de termos monitorados no Radar de Ofertas
-- ============================================================================

INSERT INTO monitored_targets (term, min_discount, active)
SELECT 'fone bluetooth', 20.00, TRUE
WHERE NOT EXISTS (SELECT 1 FROM monitored_targets WHERE term = 'fone bluetooth');

INSERT INTO monitored_targets (term, min_discount, active)
SELECT 'smartwatch', 20.00, TRUE
WHERE NOT EXISTS (SELECT 1 FROM monitored_targets WHERE term = 'smartwatch');

INSERT INTO monitored_targets (term, min_discount, active)
SELECT 'air fryer', 20.00, TRUE
WHERE NOT EXISTS (SELECT 1 FROM monitored_targets WHERE term = 'air fryer');
