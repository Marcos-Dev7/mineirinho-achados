package br.com.mineirinho.achados.service;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.config.CacheConfig;
import br.com.mineirinho.achados.domain.ClickEvent;
import br.com.mineirinho.achados.domain.Offer;
import br.com.mineirinho.achados.domain.OfferStatus;
import br.com.mineirinho.achados.dto.OfferRedirectTarget;
import br.com.mineirinho.achados.dto.StatsReport;
import br.com.mineirinho.achados.repository.ClickEventRepository;
import br.com.mineirinho.achados.repository.OfferRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Service
public class AnalyticsService {

    private static final Logger log = LoggerFactory.getLogger(AnalyticsService.class);

    private final OfferRepository offerRepository;
    private final ClickEventRepository clickEventRepository;
    private final AppProperties properties;

    public AnalyticsService(OfferRepository offerRepository,
                            ClickEventRepository clickEventRepository,
                            AppProperties properties) {
        this.offerRepository = offerRepository;
        this.clickEventRepository = clickEventRepository;
        this.properties = properties;
    }

    @Cacheable(value = CacheConfig.OFFER_REDIRECTS_CACHE, key = "#slug", unless = "#result == null")
    @Transactional(readOnly = true)
    public OfferRedirectTarget resolveRedirectTarget(String slug) {
        if (slug == null || slug.isBlank()) {
            return null;
        }
        return offerRepository.findBySlugAndStatus(slug.trim(), OfferStatus.PUBLISHED)
                .filter(offer -> offer.getAffiliateUrl() != null && !offer.getAffiliateUrl().isBlank())
                .map(offer -> new OfferRedirectTarget(offer.getId(), offer.getAffiliateUrl()))
                .orElse(null);
    }

    @CacheEvict(value = CacheConfig.OFFER_REDIRECTS_CACHE, key = "#slug")
    public void evictRedirectCache(String slug) {
        log.debug("Cache de redirect invalidado para slug='{}'", slug);
    }

    @Async("analyticsExecutor")
    @Transactional
    public void recordClickAsync(Long offerId, String rawSource, String rawIp, String rawUserAgent) {
        if (offerId == null) {
            return;
        }
        try {
            Offer offerRef = offerRepository.getReferenceById(offerId);
            String normalizedSource = normalizeSource(rawSource);
            String visitorHash = hashVisitorIp(rawIp);
            String sanitizedUa = sanitizeUserAgent(rawUserAgent);

            clickEventRepository.save(new ClickEvent(offerRef, normalizedSource, visitorHash, sanitizedUa));
            log.debug("Clique registrado async: offerId={}, source='{}'", offerId, normalizedSource);
        } catch (Exception ex) {
            log.error("Falha ao registrar clique assíncrono para offerId={}: {}", offerId, ex.getMessage());
        }
    }

    @Transactional(readOnly = true)
    public StatsReport getStatsReport() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        StatsReport.PeriodStats last24h = buildPeriodStats(now.minusHours(24));
        StatsReport.PeriodStats last7d = buildPeriodStats(now.minusDays(7));
        return new StatsReport(last24h, last7d);
    }

    private StatsReport.PeriodStats buildPeriodStats(OffsetDateTime since) {
        long offersFound = offerRepository.countByCreatedAtGreaterThanEqual(since);
        long offersPublished = offerRepository.countByStatusAndPublishedAtGreaterThanEqual(OfferStatus.PUBLISHED, since);
        long totalClicks = clickEventRepository.countByClickedAtGreaterThanEqual(since);

        List<ClickEventRepository.SourceClickProjection> rows = clickEventRepository.countClicksBySourceSince(since);
        Map<String, Long> bySource = new LinkedHashMap<>();
        for (ClickEventRepository.SourceClickProjection row : rows) {
            bySource.put(row.getSource(), row.getTotal());
        }
        return new StatsReport.PeriodStats(offersFound, offersPublished, totalClicks, bySource);
    }

    public String hashVisitorIp(String rawIp) {
        String ip = (rawIp == null || rawIp.isBlank()) ? "unknown" : rawIp.trim();
        String salted = properties.analyticsHashSalt() + ":" + ip;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(salted.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("Algoritmo SHA-256 indisponível", ex);
        }
    }

    private static String normalizeSource(String rawSource) {
        if (rawSource == null || rawSource.isBlank()) {
            return "direct";
        }
        String cleaned = rawSource.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", "");
        if (cleaned.isBlank()) {
            return "direct";
        }
        return cleaned.length() <= 64 ? cleaned : cleaned.substring(0, 64);
    }

    private static String sanitizeUserAgent(String rawUserAgent) {
        if (rawUserAgent == null || rawUserAgent.isBlank()) {
            return "";
        }
        String trimmed = rawUserAgent.trim();
        return trimmed.length() <= 512 ? trimmed : trimmed.substring(0, 512);
    }
}
