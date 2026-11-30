package br.com.mineirinho.achados.service;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.domain.OfferStatus;
import br.com.mineirinho.achados.domain.PriceHistory;
import br.com.mineirinho.achados.repository.OfferRepository;
import br.com.mineirinho.achados.repository.PriceHistoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

@Service
public class PriceHistoryService {

    private static final Logger log = LoggerFactory.getLogger(PriceHistoryService.class);

    private static final List<OfferStatus> COOLDOWN_STATUSES = List.of(
            OfferStatus.PENDING_CURATION,
            OfferStatus.PUBLISHED
    );

    private final PriceHistoryRepository priceHistoryRepository;
    private final OfferRepository offerRepository;
    private final AppProperties properties;

    public PriceHistoryService(PriceHistoryRepository priceHistoryRepository,
                               OfferRepository offerRepository,
                               AppProperties properties) {
        this.priceHistoryRepository = priceHistoryRepository;
        this.offerRepository = offerRepository;
        this.properties = properties;
    }

    @Transactional
    public void recordPrice(String mlItemId, BigDecimal price, BigDecimal originalPrice) {
        if (mlItemId == null || mlItemId.isBlank() || price == null || originalPrice == null) {
            return;
        }
        priceHistoryRepository.save(new PriceHistory(mlItemId, price, originalPrice));
    }

    @Transactional(readOnly = true)
    public boolean passesAntiHalfOfDoubleCheck(String mlItemId, BigDecimal currentPrice) {
        int historyDays = Math.max(1, properties.radar().priceHistoryDays());
        OffsetDateTime since = OffsetDateTime.now(ZoneOffset.UTC).minusDays(historyDays);
        Optional<BigDecimal> minHistoricalPrice = priceHistoryRepository.findMinPriceSince(mlItemId, since);

        if (minHistoricalPrice.isEmpty()) {
            return true;
        }

        boolean approved = currentPrice.compareTo(minHistoricalPrice.get()) <= 0;
        if (!approved) {
            log.debug("Anti-Metade-do-Dobro bloqueou {}: preço atual R$ {} > menor preço dos últimos {}d R$ {}",
                    mlItemId, currentPrice, historyDays, minHistoricalPrice.get());
        }
        return approved;
    }

    @Transactional(readOnly = true)
    public boolean isInCooldown(String mlItemId) {
        int cooldownDays = Math.max(1, properties.radar().offerCooldownDays());
        OffsetDateTime since = OffsetDateTime.now(ZoneOffset.UTC).minusDays(cooldownDays);
        boolean inCooldown = offerRepository.existsRecentByMlItemIdAndStatuses(mlItemId, COOLDOWN_STATUSES, since);
        if (inCooldown) {
            log.debug("Cooldown bloqueou {}: oferta já enviada/publicada nos últimos {} dias", mlItemId, cooldownDays);
        }
        return inCooldown;
    }
}
