package br.com.mineirinho.achados.service;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.domain.MonitoredTarget;
import br.com.mineirinho.achados.domain.Offer;
import br.com.mineirinho.achados.dto.ScrapedProduct;
import br.com.mineirinho.achados.scraper.MercadoLivreScraperService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;

@Component
public class OfferRadarScheduler {

    private static final Logger log = LoggerFactory.getLogger(OfferRadarScheduler.class);

    private final AppProperties properties;
    private final MonitoredTargetService targetService;
    private final MercadoLivreScraperService scraperService;
    private final OfferCurationService curationService;
    private final PriceHistoryService priceHistoryService;

    public OfferRadarScheduler(AppProperties properties,
                               MonitoredTargetService targetService,
                               MercadoLivreScraperService scraperService,
                               OfferCurationService curationService,
                               PriceHistoryService priceHistoryService) {
        this.properties = properties;
        this.targetService = targetService;
        this.scraperService = scraperService;
        this.curationService = curationService;
        this.priceHistoryService = priceHistoryService;
    }

    @Scheduled(cron = "${app.radar.cron:0 */30 * * * *}")
    public void runScheduledRadarCycle() {
        if (!properties.radar().enabled()) {
            log.debug("Radar de ofertas desabilitado via configuração (RADAR_ENABLED=false).");
            return;
        }
        executeRadarCycle();
    }

    public void executeRadarCycle() {
        if (!properties.scraper().hasOAuthCredentials()) {
            log.info("[RADAR] Credenciais OAuth (ML_CLIENT_ID / ML_CLIENT_SECRET) não configuradas — Radar automático em espera. Envie links meli.la/... ou /sec/... diretamente no bot.");
            return;
        }
        Instant startedAt = Instant.now();
        List<MonitoredTarget> activeTargets = targetService.listActiveTargets();
        log.info("=== [RADAR] Iniciando ciclo de monitoramento ({} alvos ativos, onlyFull={}) ===",
                activeTargets.size(), properties.radar().onlyFullOffers());

        int totalScraped = 0;
        int totalQueued = 0;
        boolean onlyFull = properties.radar().onlyFullOffers();
        int maxPerTarget = Math.max(1, properties.radar().maxOffersPerTarget());

        for (int i = 0; i < activeTargets.size(); i++) {
            MonitoredTarget target = activeTargets.get(i);
            try {
                List<ScrapedProduct> products = scraperService.searchByTerm(target.getTerm());
                totalScraped += products.size();

                int queuedForTarget = processBatch(products, target.getMinDiscount(), onlyFull, maxPerTarget);
                totalQueued += queuedForTarget;

                log.info("[RADAR] Alvo '{}' (min {}%): {} extraídos -> {} enviados para curadoria",
                        target.getTerm(), target.getMinDiscount(), products.size(), queuedForTarget);
            } catch (Exception ex) {
                log.error("[RADAR] Erro ao processar alvo '{}': {}", target.getTerm(), ex.getMessage(), ex);
            }

            boolean hasMoreRequests = (i < activeTargets.size() - 1) || properties.radar().includeDailyDeals();
            if (hasMoreRequests) {
                sleepRandomDelay();
            }
        }

        if (properties.radar().includeDailyDeals()) {
            try {
                List<ScrapedProduct> deals = scraperService.scrapeDailyDeals();
                totalScraped += deals.size();

                int queuedDeals = processBatch(
                        deals,
                        properties.radar().defaultMinDiscount(),
                        onlyFull,
                        maxPerTarget
                );
                totalQueued += queuedDeals;

                log.info("[RADAR] Página /ofertas (min {}%): {} extraídos -> {} enviados para curadoria",
                        properties.radar().defaultMinDiscount(), deals.size(), queuedDeals);
            } catch (Exception ex) {
                log.error("[RADAR] Erro ao processar página /ofertas: {}", ex.getMessage(), ex);
            }
        }

        long elapsedMs = Duration.between(startedAt, Instant.now()).toMillis();
        log.info("=== [RADAR] Ciclo finalizado em {}ms | Coletados: {} | Aprovados para curadoria: {} ===",
                elapsedMs, totalScraped, totalQueued);
    }

    private int processBatch(List<ScrapedProduct> products,
                             BigDecimal minDiscount,
                             boolean onlyFull,
                             int maxToQueue) {
        if (products.isEmpty()) {
            return 0;
        }
        List<ScrapedProduct> sorted = products.stream()
                .sorted(Comparator.comparing(ScrapedProduct::discountPercent, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();

        int queued = 0;
        for (ScrapedProduct product : sorted) {
            if (queued >= maxToQueue) {
                priceHistoryService.recordPrice(product.mlItemId(), product.price(), product.originalPrice());
                continue;
            }
            Optional<Offer> approved = curationService.evaluateAndQueueRadarProduct(product, minDiscount, onlyFull);
            if (approved.isPresent()) {
                queued++;
            }
        }
        return queued;
    }

    private void sleepRandomDelay() {
        long minDelay = Math.max(0L, properties.radar().minDelayMs());
        long maxDelay = Math.max(minDelay + 1L, properties.radar().maxDelayMs());
        long delayMs = ThreadLocalRandom.current().nextLong(minDelay, maxDelay + 1L);
        try {
            log.debug("[RADAR] Aguardando {}ms antes da próxima requisição (anti-rate-limit)...", delayMs);
            Thread.sleep(delayMs);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            log.warn("[RADAR] Delay interrompido.");
        }
    }
}
