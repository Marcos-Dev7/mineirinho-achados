package br.com.mineirinho.achados.service;

import br.com.mineirinho.achados.bot.TelegramApiClient;
import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.domain.MediaAsset;
import br.com.mineirinho.achados.domain.Offer;
import br.com.mineirinho.achados.domain.OfferStatus;
import br.com.mineirinho.achados.dto.ScrapedProduct;
import br.com.mineirinho.achados.repository.OfferRepository;
import br.com.mineirinho.achados.scraper.MercadoLivreBlockedException;
import br.com.mineirinho.achados.scraper.MercadoLivreScraperException;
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
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

@Service
public class OfferCurationService {

    private static final Logger log = LoggerFactory.getLogger(OfferCurationService.class);

    private final OfferRepository offerRepository;
    private final PriceHistoryService priceHistoryService;
    private final CopyFormatterService copyFormatterService;
    private final MercadoLivreScraperService scraperService;
    private final TelegramApiClient telegramApiClient;
    private final AnalyticsService analyticsService;
    private final MediaAssetService mediaAssetService;
    private final WahaWhatsAppService wahaWhatsAppService;
    private final AppProperties properties;
    private final TransactionTemplate transactionTemplate;

    public OfferCurationService(OfferRepository offerRepository,
                                PriceHistoryService priceHistoryService,
                                CopyFormatterService copyFormatterService,
                                MercadoLivreScraperService scraperService,
                                TelegramApiClient telegramApiClient,
                                AnalyticsService analyticsService,
                                MediaAssetService mediaAssetService,
                                WahaWhatsAppService wahaWhatsAppService,
                                AppProperties properties,
                                TransactionTemplate transactionTemplate) {
        this.offerRepository = offerRepository;
        this.priceHistoryService = priceHistoryService;
        this.copyFormatterService = copyFormatterService;
        this.scraperService = scraperService;
        this.telegramApiClient = telegramApiClient;
        this.analyticsService = analyticsService;
        this.mediaAssetService = mediaAssetService;
        this.wahaWhatsAppService = wahaWhatsAppService;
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
     */
    public DirectPublishResult ingestAndPublishAffiliateUrl(String affiliateUrl) {
        return ingestAndPublishAffiliateMessage(affiliateUrl, affiliateUrl, null);
    }

    /**
     * Publicação Direta em 1 passo com Fallback Inteligente usando foto/legenda do Telegram
     * caso o Mercado Livre bloqueie o scraping HTML com /gz/account-verification.
     */
    public DirectPublishResult ingestAndPublishAffiliateMessage(String affiliateUrl,
                                                                String rawMessageText,
                                                                String photoFileId) {
        if (!copyFormatterService.isValidAffiliateUrl(affiliateUrl)) {
            throw new IllegalArgumentException("URL oficial de afiliado inválida.");
        }

        try {
            MercadoLivreScraperService.SocialPageResult socialResult = scraperService.scrapeProductWithRelated(affiliateUrl, 3);
            ScrapedProduct mainProduct = socialResult.mainProduct();

            String fallbackLocalImage = null;
            if ((mainProduct.imageUrl() == null || mainProduct.imageUrl().isBlank())
                    && photoFileId != null && !photoFileId.isBlank()) {
                fallbackLocalImage = downloadAndStoreTelegramPhoto(photoFileId)
                        .map(StoredTelegramPhoto::localImageUrl)
                        .orElse(null);
            }

            String effectiveImage = (mainProduct.imageUrl() != null && !mainProduct.imageUrl().isBlank())
                    ? mainProduct.imageUrl()
                    : fallbackLocalImage;

            ScrapedProduct resolvedMain = new ScrapedProduct(
                    mainProduct.mlItemId(),
                    mainProduct.titleRaw(),
                    mainProduct.price(),
                    mainProduct.originalPrice(),
                    mainProduct.discountPercent(),
                    effectiveImage,
                    mainProduct.permalink(),
                    mainProduct.full()
            );

            DirectTxResult txResult = transactionTemplate.execute(status -> {
                priceHistoryService.recordPrice(resolvedMain.mlItemId(), resolvedMain.price(), resolvedMain.originalPrice());

                Offer mainOffer = buildOfferEntity(resolvedMain);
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
            return DirectPublishResult.published(approval, txResult.relatedPendingOffers());
        } catch (MercadoLivreScraperException scraperEx) {
            return handleScraperBlockedOrFailedFallback(affiliateUrl, rawMessageText, photoFileId, scraperEx);
        }
    }

    private DirectPublishResult handleScraperBlockedOrFailedFallback(String affiliateUrl,
                                                                     String rawMessageText,
                                                                     String photoFileId,
                                                                     MercadoLivreScraperException scraperEx) {
        Optional<CopyFormatterService.ExtractedPrices> pricesOpt =
                copyFormatterService.extractPricesFromCaption(rawMessageText);
        String extractedTitle = copyFormatterService.extractTitleFromMessage(rawMessageText, affiliateUrl);
        boolean hasTitle = extractedTitle != null && !extractedTitle.isBlank();
        boolean hasPhoto = photoFileId != null && !photoFileId.isBlank();

        if (!hasTitle && !hasPhoto && pricesOpt.isEmpty()) {
            throw scraperEx;
        }
        if (!(scraperEx instanceof MercadoLivreBlockedException) && !hasTitle && pricesOpt.isEmpty()) {
            throw scraperEx;
        }

        Optional<StoredTelegramPhoto> storedPhotoOpt = hasPhoto
                ? downloadAndStoreTelegramPhoto(photoFileId)
                : Optional.empty();
        String localImageUrl = storedPhotoOpt.map(StoredTelegramPhoto::localImageUrl).orElse(null);
        String titleRaw = hasTitle ? truncate(extractedTitle, 500) : "Oferta Especial Mercado Livre";
        String mlItemId = MercadoLivreScraperService.extractMlItemId(rawMessageText)
                .or(() -> MercadoLivreScraperService.extractMlItemId(affiliateUrl))
                .orElseGet(() -> "MLTG-" + UUID.randomUUID().toString().replace("-", "").substring(0, 12).toUpperCase(Locale.ROOT));

        // Cenário A: mensagem já contém título/foto + preço -> publica imediatamente
        if (pricesOpt.isPresent()) {
            CopyFormatterService.ExtractedPrices prices = pricesOpt.get();
            BigDecimal discount = ScrapedProduct.calculateDiscountPercent(prices.originalPrice(), prices.price());
            ScrapedProduct fallbackProduct = new ScrapedProduct(
                    mlItemId,
                    titleRaw,
                    prices.price(),
                    prices.originalPrice(),
                    discount,
                    localImageUrl,
                    affiliateUrl.trim(),
                    false
            );

            Offer published = transactionTemplate.execute(status -> {
                priceHistoryService.recordPrice(mlItemId, prices.price(), prices.originalPrice());
                Offer offer = buildOfferEntity(fallbackProduct);
                markAsPublished(offer, affiliateUrl);
                return offerRepository.save(offer);
            });

            log.info("Fallback inteligente (Cenário A): oferta {} publicada com dados do Telegram.", published.getId());
            ApprovalResult approval = publishOfferAndBuildResult(published);
            return DirectPublishResult.published(approval, List.of());
        }

        // Cenário B: bloqueio sem preço na legenda -> salva rascunho pendente e solicita apenas o valor via Reply
        Offer draft = transactionTemplate.execute(status -> {
            Offer offer = new Offer();
            offer.setMlItemId(mlItemId);
            offer.setTitleRaw(titleRaw);
            offer.setTitleClean(copyFormatterService.cleanTitle(titleRaw));
            offer.setPrice(new BigDecimal("0.01"));
            offer.setOriginalPrice(new BigDecimal("0.01"));
            offer.setDiscountPercent(BigDecimal.ZERO);
            offer.setFull(false);
            offer.setImageUrl(localImageUrl);
            offer.setPermalink(affiliateUrl.trim());
            offer.setAffiliateUrl(affiliateUrl.trim());
            offer.setStatus(OfferStatus.PENDING_CURATION);
            return offerRepository.save(offer);
        });

        String prompt = "⚠️ O Mercado Livre bloqueou a leitura automática do preço.\n\n"
                + "📦 <b>" + CopyFormatterService.escapeHtml(titleRaw) + "</b>\n\n"
                + "👉 Responda (Reply) esta mensagem apenas com o valor (ex: <code>49,90</code> ou <code>79,90 por 49,90</code>) para publicar agora.";

        Optional<Long> promptMsgId = storedPhotoOpt.isPresent()
                ? telegramApiClient.sendAdminPhotoBytes(
                        storedPhotoOpt.get().bytes(), storedPhotoOpt.get().filename(), prompt, "HTML")
                : telegramApiClient.sendAdminMessage(prompt, "HTML");

        promptMsgId.ifPresent(messageId -> {
            draft.setTelegramAdminMessageId(messageId);
            offerRepository.save(draft);
        });

        log.info("Fallback inteligente (Cenário B): rascunho {} aguardando preço via Reply (adminMsgId={}).",
                draft.getId(), promptMsgId.orElse(null));
        return DirectPublishResult.pendingPrice();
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
     * Processa um Reply a uma mensagem pendente:
     * - Se o rascunho já possui affiliateUrl (Cenário B), lê o preço respondido e publica imediatamente.
     * - Caso contrário (card normal de curadoria), exige e valida a URL oficial de afiliado.
     */
    public ApprovalResult handleReplyToPendingOffer(Long replyToMessageId, String replyText) {
        if (replyToMessageId == null) {
            return ApprovalResult.failure("Não foi possível identificar a mensagem original da oferta.");
        }

        Optional<Offer> existingOpt = offerRepository.findByTelegramAdminMessageId(replyToMessageId);
        if (existingOpt.isEmpty()) {
            return ApprovalResult.failure(
                    "Nenhuma oferta pendente encontrada para essa mensagem. Responda diretamente ao card de curadoria."
            );
        }

        Offer existing = existingOpt.get();
        if (existing.getAffiliateUrl() != null && !existing.getAffiliateUrl().isBlank()
                && existing.getStatus() == OfferStatus.PENDING_CURATION) {
            return approvePendingDraftWithPriceByReply(replyToMessageId, replyText);
        }

        Optional<String> urlOpt = copyFormatterService.extractFirstUrl(replyText);
        if (urlOpt.isEmpty()) {
            return ApprovalResult.failure(
                    "Nenhuma URL encontrada na resposta. Cole seu link oficial de afiliado (https://mercadolivre.com/sec/... ou https://meli.la/...)."
            );
        }
        return approveAndPublishByReply(replyToMessageId, urlOpt.get());
    }

    public ApprovalResult approvePendingDraftWithPriceByReply(Long replyToMessageId, String priceText) {
        Optional<CopyFormatterService.ExtractedPrices> pricesOpt = copyFormatterService.extractPricesFromReply(priceText);
        if (pricesOpt.isEmpty()) {
            return ApprovalResult.failure(
                    "Não consegui identificar o preço. Responda apenas com o valor (ex: 49,90 ou 79,90 por 49,90)."
            );
        }

        CopyFormatterService.ExtractedPrices prices = pricesOpt.get();
        ApprovalTxResult txResult = transactionTemplate.execute(status -> {
            Optional<Offer> offerOpt = offerRepository.findByTelegramAdminMessageId(replyToMessageId);
            if (offerOpt.isEmpty()) {
                return ApprovalTxResult.error("Rascunho pendente não encontrado para essa mensagem.");
            }
            Offer offer = offerOpt.get();
            if (offer.getStatus() == OfferStatus.PUBLISHED) {
                return ApprovalTxResult.error("Esta oferta já foi publicada anteriormente com o slug: " + offer.getSlug());
            }
            if (offer.getStatus() == OfferStatus.IGNORED) {
                return ApprovalTxResult.error("Esta oferta está marcada como ignorada.");
            }
            if (offer.getAffiliateUrl() == null || offer.getAffiliateUrl().isBlank()) {
                return ApprovalTxResult.error("Este card ainda aguarda o link de afiliado (/sec/ ou meli.la).");
            }

            offer.setPrice(prices.price());
            offer.setOriginalPrice(prices.originalPrice());
            offer.setDiscountPercent(ScrapedProduct.calculateDiscountPercent(prices.originalPrice(), prices.price()));
            markAsPublished(offer, offer.getAffiliateUrl());
            priceHistoryService.recordPrice(offer.getMlItemId(), prices.price(), prices.originalPrice());
            return ApprovalTxResult.ok(offerRepository.save(offer));
        });

        if (txResult == null || txResult.errorMessage() != null) {
            return ApprovalResult.failure(txResult != null ? txResult.errorMessage() : "Erro ao publicar oferta.");
        }
        return publishOfferAndBuildResult(txResult.offer());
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

        Optional<Long> channelMessageId;
        if (published.getImageUrl() != null && published.getImageUrl().startsWith("/media/")) {
            Optional<MediaAsset> localMedia = mediaAssetService.findByImageUrl(published.getImageUrl());
            if (localMedia.isPresent()) {
                channelMessageId = telegramApiClient.sendPublicChannelPhotoBytes(
                        localMedia.get().getData(),
                        localMedia.get().getId() + ".jpg",
                        telegramCopy,
                        "HTML"
                );
            } else {
                channelMessageId = telegramApiClient.sendPublicChannelPhoto(null, telegramCopy, "HTML");
            }
        } else {
            channelMessageId = telegramApiClient.sendPublicChannelPhoto(
                    published.getImageUrl(),
                    telegramCopy,
                    "HTML"
            );
        }

        try {
            wahaWhatsAppService.sendOffer(published, whatsappCopy);
        } catch (Exception ex) {
            log.warn("Falha inesperada ao acionar WAHA para oferta id={}: {}", published.getId(), ex.getMessage());
        }

        log.info("Oferta publicada: id={}, mlItemId={}, slug='{}', channelMsgId={}",
                published.getId(), published.getMlItemId(), slug, channelMessageId.orElse(null));

        return ApprovalResult.success(published, whatsappCopy, telegramRedirectUrl, channelMessageId.isPresent());
    }

    private Optional<StoredTelegramPhoto> downloadAndStoreTelegramPhoto(String fileId) {
        Optional<TelegramApiClient.DownloadedPhoto> downloadedOpt = telegramApiClient.downloadPhoto(fileId);
        if (downloadedOpt.isEmpty()) {
            return Optional.empty();
        }
        TelegramApiClient.DownloadedPhoto downloaded = downloadedOpt.get();
        String localUrl = mediaAssetService.saveMedia(downloaded.data(), downloaded.contentType());
        return Optional.of(new StoredTelegramPhoto(localUrl, downloaded.data(), downloaded.filename()));
    }

    private record StoredTelegramPhoto(String localImageUrl, byte[] bytes, String filename) {
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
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

    public record DirectPublishResult(ApprovalResult approval, List<Offer> relatedOffers, boolean awaitingPrice) {
        public DirectPublishResult(ApprovalResult approval, List<Offer> relatedOffers) {
            this(approval, relatedOffers, false);
        }

        public static DirectPublishResult published(ApprovalResult approval, List<Offer> relatedOffers) {
            return new DirectPublishResult(approval, relatedOffers, false);
        }

        public static DirectPublishResult pendingPrice() {
            return new DirectPublishResult(null, List.of(), true);
        }
    }
}
