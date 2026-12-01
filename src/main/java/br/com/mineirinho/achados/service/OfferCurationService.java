package br.com.mineirinho.achados.service;

import br.com.mineirinho.achados.bot.TelegramApiClient;
import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.domain.Offer;
import br.com.mineirinho.achados.domain.OfferStatus;
import br.com.mineirinho.achados.dto.ScrapedProduct;
import br.com.mineirinho.achados.repository.OfferRepository;
import br.com.mineirinho.achados.scraper.MercadoLivreScraperService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;

@Service
public class OfferCurationService {

    private static final Logger log = LoggerFactory.getLogger(OfferCurationService.class);

    private final OfferRepository offerRepository;
    private final PriceHistoryService priceHistoryService;
    private final CopyFormatterService copyFormatterService;
    private final MercadoLivreScraperService scraperService;
    private final TelegramApiClient telegramApiClient;
    private final AnalyticsService analyticsService;
    private final AppProperties properties;
    private final TransactionTemplate transactionTemplate;

    public OfferCurationService(OfferRepository offerRepository,
                                PriceHistoryService priceHistoryService,
                                CopyFormatterService copyFormatterService,
                                MercadoLivreScraperService scraperService,
                                TelegramApiClient telegramApiClient,
                                AnalyticsService analyticsService,
                                AppProperties properties,
                                TransactionTemplate transactionTemplate) {
        this.offerRepository = offerRepository;
        this.priceHistoryService = priceHistoryService;
        this.copyFormatterService = copyFormatterService;
        this.scraperService = scraperService;
        this.telegramApiClient = telegramApiClient;
        this.analyticsService = analyticsService;
        this.properties = properties;
        this.transactionTemplate = transactionTemplate;
    }

    /**
     * Avalia um produto coletado pelo Radar (ou comando /buscar) aplicando
     * registro de histórico, filtros de qualidade, anti-"metade do dobro" e cooldown.
     */
    public Optional<Offer> evaluateAndQueueRadarProduct(ScrapedProduct product,
                                                        BigDecimal minDiscount,
                                                        boolean onlyFull) {
        if (product == null || product.mlItemId() == null || product.price() == null) {
            return Optional.empty();
        }

        Offer saved = transactionTemplate.execute(status -> {
            // Verifica histórico de 30 dias antes de gravar a nova observação
            boolean passesHistory = priceHistoryService.passesAntiHalfOfDoubleCheck(product.mlItemId(), product.price());

            // Sempre registra todo preço coletado na tabela price_history
            priceHistoryService.recordPrice(product.mlItemId(), product.price(), product.originalPrice());

            // Filtros de qualidade do radar automático
            if (!product.hasRealDiscount()) {
                return null;
            }
            BigDecimal requiredDiscount = minDiscount != null ? minDiscount : properties.radar().defaultMinDiscount();
            if (product.discountPercent().compareTo(requiredDiscount) < 0) {
                return null;
            }
            if (onlyFull && !product.full()) {
                return null;
            }
            if (!passesHistory) {
                return null;
            }
            if (priceHistoryService.isInCooldown(product.mlItemId())) {
                return null;
            }

            return createPendingOffer(product);
        });

        if (saved == null) {
            return Optional.empty();
        }

        notifyAdminForCuration(saved, false);
        return Optional.of(saved);
    }

    /**
     * Modo Garimpo Rápido: admin cola um link direto do ML.
     * Ignora cooldown e desconto mínimo, mas ainda registra histórico de preço.
     */
    public Offer ingestManualProductUrl(String productUrl) {
        ScrapedProduct scraped = scraperService.scrapeProductPage(productUrl);
        Offer saved = transactionTemplate.execute(status -> {
            priceHistoryService.recordPrice(scraped.mlItemId(), scraped.price(), scraped.originalPrice());
            return createPendingOffer(scraped);
        });
        notifyAdminForCuration(saved, true);
        return saved;
    }

    /**
     * Executa busca imediata (/buscar <termo>) e envia até maxResults melhores achados aprovados.
     */
    public List<Offer> searchNowAndQueueBest(String term, int maxResults) {
        List<ScrapedProduct> scrapedList = scraperService.searchByTerm(term);
        if (scrapedList.isEmpty()) {
            return List.of();
        }

        List<ScrapedProduct> sorted = scrapedList.stream()
                .sorted(Comparator.comparing(ScrapedProduct::discountPercent, Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();

        BigDecimal minDiscount = properties.radar().defaultMinDiscount();
        boolean onlyFull = properties.radar().onlyFullOffers();

        List<Offer> queued = new ArrayList<>();
        for (ScrapedProduct product : sorted) {
            if (queued.size() >= maxResults) {
                // Ainda assim registra histórico de preços dos demais itens coletados
                priceHistoryService.recordPrice(product.mlItemId(), product.price(), product.originalPrice());
                continue;
            }
            evaluateAndQueueRadarProduct(product, minDiscount, onlyFull).ifPresent(queued::add);
        }
        return queued;
    }

    /**
     * Publicação Direta em 1 passo: admin cola uma URL oficial de afiliado (meli.la ou /sec/).
     * Extrai o produto principal, publica imediatamente como PUBLISHED no canal e na vitrine,
     * devolve a Copy WhatsApp e enfileira até 3 relacionados com desconto como PENDING_CURATION.
     */
    public DirectPublishResult ingestAndPublishAffiliateUrl(String affiliateUrl) {
        if (!copyFormatterService.isValidAffiliateUrl(affiliateUrl)) {
            throw new IllegalArgumentException("URL oficial de afiliado inválida.");
        }

        MercadoLivreScraperService.SocialPageResult socialResult = scraperService.scrapeProductWithRelated(affiliateUrl, 3);
        ScrapedProduct mainProduct = socialResult.mainProduct();

        DirectTxResult txResult = transactionTemplate.execute(status -> {
            priceHistoryService.recordPrice(mainProduct.mlItemId(), mainProduct.price(), mainProduct.originalPrice());

            Offer mainOffer = buildOfferEntity(mainProduct);
            markAsPublished(mainOffer, affiliateUrl);
            Offer published = offerRepository.save(mainOffer);

            List<Offer> relatedOffers = new ArrayList<>();
            for (ScrapedProduct related : socialResult.relatedDiscountedProducts()) {
                if (!priceHistoryService.isInCooldown(related.mlItemId())) {
                    priceHistoryService.recordPrice(related.mlItemId(), related.price(), related.originalPrice());
                    relatedOffers.add(createPendingOffer(related));
                }
            }
            return new DirectTxResult(published, relatedOffers);
        });

        ApprovalResult approval = publishOfferAndBuildResult(txResult.publishedOffer());
        return new DirectPublishResult(approval, txResult.relatedPendingOffers());
    }

    public void notifyPendingOffersForCuration(List<Offer> pendingOffers) {
        if (pendingOffers == null || pendingOffers.isEmpty()) {
            return;
        }
        for (Offer offer : pendingOffers) {
            notifyAdminForCuration(offer, false);
        }
    }

    /**
     * Aprova e publica uma oferta pendente quando o admin responde (Reply) com seu link oficial de afiliado.
     */
    public ApprovalResult approveAndPublishByReply(Long replyToMessageId, String affiliateUrl) {
        if (replyToMessageId == null) {
            return ApprovalResult.failure("Não foi possível identificar a mensagem original da oferta.");
        }

        if (!copyFormatterService.isValidAffiliateUrl(affiliateUrl)) {
            return ApprovalResult.failure(
                    "Link de afiliado inválido. Cole um link oficial do Mercado Livre no formato "
                            + "https://mercadolivre.com/sec/... ou https://meli.la/..."
            );
        }

        ApprovalTxResult txResult = transactionTemplate.execute(status -> {
            Optional<Offer> offerOpt = offerRepository.findByTelegramAdminMessageId(replyToMessageId);
            if (offerOpt.isEmpty()) {
                return ApprovalTxResult.error(
                        "Nenhuma oferta pendente encontrada para essa mensagem. Responda diretamente ao card de curadoria."
                );
            }

            Offer offer = offerOpt.get();
            if (offer.getStatus() == OfferStatus.PUBLISHED) {
                return ApprovalTxResult.error(
                        "Esta oferta já foi publicada anteriormente com o slug: " + offer.getSlug()
                );
            }
            if (offer.getStatus() == OfferStatus.IGNORED) {
                return ApprovalTxResult.error("Esta oferta está marcada como ignorada.");
            }

            markAsPublished(offer, affiliateUrl);
            return ApprovalTxResult.ok(offerRepository.save(offer));
        });

        if (txResult == null || txResult.errorMessage() != null) {
            return ApprovalResult.failure(txResult != null ? txResult.errorMessage() : "Erro ao publicar oferta.");
        }

        return publishOfferAndBuildResult(txResult.offer());
    }

    private ApprovalResult publishOfferAndBuildResult(Offer published) {
        String slug = published.getSlug();
        analyticsService.evictRedirectCache(slug);

        String baseUrl = properties.normalizedBaseUrl();
        String telegramRedirectUrl = baseUrl + "/ir/" + slug + "?src=tg";
        String whatsappRedirectUrl = baseUrl + "/ir/" + slug + "?src=wpp";

        String telegramCopy = copyFormatterService.buildTelegramChannelCopy(published, telegramRedirectUrl);
        String whatsappCopy = copyFormatterService.buildWhatsAppCopy(published, whatsappRedirectUrl);

        Optional<Long> channelMessageId = telegramApiClient.sendPublicChannelPhoto(
                published.getImageUrl(),
                telegramCopy,
                "HTML"
        );

        log.info("Oferta publicada: id={}, mlItemId={}, slug='{}', channelMsgId={}",
                published.getId(), published.getMlItemId(), slug, channelMessageId.orElse(null));

        return ApprovalResult.success(published, whatsappCopy, telegramRedirectUrl, channelMessageId.isPresent());
    }

    private void markAsPublished(Offer offer, String affiliateUrl) {
        String titleClean = copyFormatterService.cleanTitle(offer.getTitleRaw());
        String slug = copyFormatterService.generateUniqueSlug(titleClean);

        offer.setTitleClean(titleClean);
        offer.setSlug(slug);
        offer.setAffiliateUrl(affiliateUrl.trim());
        offer.setStatus(OfferStatus.PUBLISHED);
        offer.setPublishedAt(OffsetDateTime.now(ZoneOffset.UTC));
    }

    private record DirectTxResult(Offer publishedOffer, List<Offer> relatedPendingOffers) {
    }

    private record ApprovalTxResult(Offer offer, String errorMessage) {
        static ApprovalTxResult ok(Offer offer) {
            return new ApprovalTxResult(offer, null);
        }

        static ApprovalTxResult error(String message) {
            return new ApprovalTxResult(null, message);
        }
    }

    private Offer createPendingOffer(ScrapedProduct product) {
        Offer offer = buildOfferEntity(product);
        offer.setStatus(OfferStatus.PENDING_CURATION);
        return offerRepository.save(offer);
    }

    private Offer buildOfferEntity(ScrapedProduct product) {
        Offer offer = new Offer();
        offer.setMlItemId(product.mlItemId());
        offer.setTitleRaw(product.titleRaw());
        offer.setTitleClean(copyFormatterService.cleanTitle(product.titleRaw()));
        offer.setPrice(product.price());
        offer.setOriginalPrice(product.originalPrice());
        offer.setDiscountPercent(product.discountPercent());
        offer.setFull(product.full());
        offer.setImageUrl(product.imageUrl());
        offer.setPermalink(product.permalink());
        return offer;
    }

    private void notifyAdminForCuration(Offer offer, boolean manualPick) {
        String caption = copyFormatterService.buildCurationCaption(offer, manualPick);
        Optional<Long> adminMessageId = telegramApiClient.sendAdminPhoto(offer.getImageUrl(), caption, "HTML");
        adminMessageId.ifPresent(messageId -> {
            offer.setTelegramAdminMessageId(messageId);
            offerRepository.save(offer);
            log.info("Card de curadoria enviado ao admin: offerId={}, mlItemId={}, adminMsgId={}",
                    offer.getId(), offer.getMlItemId(), messageId);
        });
    }

    public record ApprovalResult(
            boolean approved,
            String errorMessage,
            Offer offer,
            String whatsappCopy,
            String telegramRedirectUrl,
            boolean postedToChannel
    ) {
        public static ApprovalResult success(Offer offer,
                                             String whatsappCopy,
                                             String telegramRedirectUrl,
                                             boolean postedToChannel) {
            return new ApprovalResult(true, null, offer, whatsappCopy, telegramRedirectUrl, postedToChannel);
        }

        public static ApprovalResult failure(String errorMessage) {
            return new ApprovalResult(false, errorMessage, null, null, null, false);
        }
    }

    public record DirectPublishResult(ApprovalResult approval, List<Offer> relatedOffers) {
    }
}
