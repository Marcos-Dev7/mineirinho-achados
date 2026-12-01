package br.com.mineirinho.achados.scraper;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.dto.ScrapedProduct;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Connection;
import org.jsoup.HttpStatusException;
import org.jsoup.Jsoup;
import org.jsoup.nodes.DataNode;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.select.Elements;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class MercadoLivreScraperService {

    private static final Logger log = LoggerFactory.getLogger(MercadoLivreScraperService.class);

    private static final String ML_SEARCH_URL_TEMPLATE = "https://lista.mercadolivre.com.br/%s_NoIndex_True";
    private static final String ML_DEALS_URL = "https://www.mercadolivre.com.br/ofertas";

    private static final Pattern MLB_ID_PATTERN = Pattern.compile("(?<!\\d-)(MLB)-?(\\d{6,15})", Pattern.CASE_INSENSITIVE);
    private static final Pattern EXPLICIT_ITEM_ID_PARAM_PATTERN = Pattern.compile(
            "(?:item_id(?:%3A|:|=)|[?&#]wid=)(MLB-?\\d{6,15})", Pattern.CASE_INSENSITIVE);
    private static final Pattern EXPLICIT_JSON_ITEM_ID_PATTERN = Pattern.compile(
            "\"item_id\"\\s*:\\s*\"(MLB-?\\d{6,15})\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern METADATA_ID_PATTERN = Pattern.compile(
            "\"metadata\"\\s*:\\s*\\{[^}]{0,250}\"id\"\\s*:\\s*\"(MLB-?\\d{6,15})\"", Pattern.CASE_INSENSITIVE);
    private static final Pattern PRODUTO_LINK_MLB_PATTERN = Pattern.compile(
            "produto\\.mercadolivre\\.com\\.br(?:/|\\\\u002F)(MLB-?\\d{6,15})", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMAGE_VARIANT_PATTERN = Pattern.compile(
            "-(I|V|W|S|P)(\\.jpg|\\.jpeg|\\.webp)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PRICE_NUMBER_PATTERN = Pattern.compile(
            "(\\d{1,3}(?:\\.\\d{3})*|\\d+)(?:,(\\d{1,2}))?");
    private static final Pattern OG_PRICE_PATTERN = Pattern.compile(
            "R\\$\\s*(\\d{1,3}(?:\\.\\d{3})*|\\d+)(?:,(\\d{1,2}))?", Pattern.CASE_INSENSITIVE);

    private final AppProperties properties;
    private final RestClient mercadoLivreRestClient;
    private final ObjectMapper objectMapper;

    public MercadoLivreScraperService(AppProperties properties,
                                      @Qualifier("mercadoLivreRestClient") RestClient mercadoLivreRestClient,
                                      ObjectMapper objectMapper) {
        this.properties = properties;
        this.mercadoLivreRestClient = mercadoLivreRestClient;
        this.objectMapper = objectMapper;
    }

    public List<ScrapedProduct> searchByTerm(String term) {
        if (term == null || term.isBlank()) {
            return List.of();
        }
        String formattedTerm = formatSearchTerm(term);
        String url = String.format(ML_SEARCH_URL_TEMPLATE, formattedTerm);
        log.info("Scraper ML: buscando termo='{}' em {}", term, url);
        try {
            Document doc = fetchDocument(url);
            List<ScrapedProduct> products = parseListingDocument(doc);
            if (products.isEmpty() && isSuspiciousTrafficGate(doc)) {
                log.warn("Scraper ML: busca termo='{}' bloqueada pela verificação anti-bot do Mercado Livre (/gz/account-verification).", term);
            } else {
                log.info("Scraper ML: termo='{}' retornou {} produtos válidos", term, products.size());
            }
            return products;
        } catch (IOException ex) {
            log.warn("Scraper ML: falha ao buscar termo='{}' ({}): {}", term, url, ex.getMessage());
            return List.of();
        }
    }

    public List<ScrapedProduct> scrapeDailyDeals() {
        log.info("Scraper ML: coletando ofertas públicas em {}", ML_DEALS_URL);
        try {
            Document doc = fetchDocument(ML_DEALS_URL);
            List<ScrapedProduct> products = parseListingDocument(doc);
            if (products.isEmpty() && isSuspiciousTrafficGate(doc)) {
                log.warn("Scraper ML: página /ofertas bloqueada pela verificação anti-bot do Mercado Livre (/gz/account-verification).");
            } else {
                log.info("Scraper ML: página de ofertas retornou {} produtos válidos", products.size());
            }
            return products;
        } catch (IOException ex) {
            log.warn("Scraper ML: falha ao coletar ofertas ({}): {}", ML_DEALS_URL, ex.getMessage());
            return List.of();
        }
    }

    public record SocialPageResult(ScrapedProduct mainProduct, List<ScrapedProduct> relatedDiscountedProducts) {
    }

    public ScrapedProduct scrapeProductPage(String rawUrl) {
        return scrapeProductWithRelated(rawUrl, 0).mainProduct();
    }

    public SocialPageResult scrapeProductWithRelated(String rawUrl, int maxRelated) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new MercadoLivreScraperException("URL do produto não informada.");
        }
        String trimmedUrl = rawUrl.trim();
        log.info("Scraper ML: extraindo página individual {}", trimmedUrl);
        try {
            Connection.Response response = connect(trimmedUrl).execute();
            String finalUrl = response.url() != null ? response.url().toString() : trimmedUrl;
            Document doc = response.parse();

            if (isSuspiciousTrafficGate(doc)) {
                throw new MercadoLivreBlockedException(
                        "O Mercado Livre retornou uma página de verificação anti-bot para esta URL.");
            }

            // Camada 1: extrai MLB_ID e tenta API pública de itens (/items/{mlItemId})
            ScrapedProduct mainProduct = null;
            Optional<String> mlItemIdOpt = extractProductMlItemId(doc, finalUrl, trimmedUrl);
            if (mlItemIdOpt.isPresent()) {
                Optional<ScrapedProduct> apiProduct = fetchFromPublicApi(mlItemIdOpt.get());
                if (apiProduct.isPresent()) {
                    log.info("Scraper ML: produto {} extraído via API pública de itens", mlItemIdOpt.get());
                    mainProduct = apiProduct.get();
                }
            }

            // Camada 2: fallback para HTML, JSON-LD, OpenGraph, __PRELOADED_STATE__ e poly-card
            if (mainProduct == null) {
                mainProduct = parseProductDocument(doc, finalUrl);
            }

            List<ScrapedProduct> related = maxRelated > 0
                    ? extractRelatedDiscountedProducts(doc, mainProduct.mlItemId(), maxRelated)
                    : List.of();
            return new SocialPageResult(mainProduct, related);
        } catch (MercadoLivreScraperException ex) {
            throw ex;
        } catch (HttpStatusException ex) {
            if (ex.getStatusCode() == 403 || ex.getStatusCode() == 429) {
                throw new MercadoLivreBlockedException(
                        "O Mercado Livre bloqueou a requisição (HTTP " + ex.getStatusCode() + ").", ex);
            }
            throw new MercadoLivreScraperException(
                    "Não foi possível acessar a página do Mercado Livre (HTTP " + ex.getStatusCode() + ").", ex);
        } catch (IOException ex) {
            throw new MercadoLivreScraperException(
                    "Não foi possível acessar a página do Mercado Livre: " + ex.getMessage(), ex);
        }
    }

    public List<ScrapedProduct> extractRelatedDiscountedProducts(Document doc, String mainMlItemId, int maxRelated) {
        if (maxRelated <= 0) {
            return List.of();
        }
        return parseListingDocument(doc).stream()
                .filter(p -> mainMlItemId == null || !p.mlItemId().equalsIgnoreCase(mainMlItemId))
                .filter(ScrapedProduct::hasRealDiscount)
                .sorted(Comparator.comparing(ScrapedProduct::discountPercent, Comparator.nullsLast(Comparator.reverseOrder())))
                .limit(maxRelated)
                .toList();
    }

    public List<ScrapedProduct> parseListingDocument(Document doc) {
        Map<String, ScrapedProduct> uniqueByItemId = new LinkedHashMap<>();

        // 1. Seletores HTML tradicionais e poly-card
        Elements cards = doc.select(
                "li.ui-search-layout__item, div.ui-search-layout__item, div.poly-card, li.promotion-item, div.andes-card.poly-card");
        boolean hasSearchItems = !doc.select("li.ui-search-layout__item, div.ui-search-layout__item").isEmpty();
        for (Element card : cards) {
            if (card.hasClass("poly-card") && card.closest(".ui-search-layout__item") != null && hasSearchItems) {
                continue;
            }
            extractCard(card).ifPresent(product -> uniqueByItemId.putIfAbsent(product.mlItemId(), product));
        }

        // 2. JSON embutido em __PRELOADED_STATE__ / polycards
        for (ScrapedProduct product : extractProductsFromEmbeddedState(doc)) {
            uniqueByItemId.putIfAbsent(product.mlItemId(), product);
        }

        // 3. Dados estruturados JSON-LD (Product / ItemList)
        for (ScrapedProduct product : extractProductsFromJsonLd(doc)) {
            uniqueByItemId.putIfAbsent(product.mlItemId(), product);
        }

        return new ArrayList<>(uniqueByItemId.values());
    }

    public ScrapedProduct parseProductDocument(Document doc, String sourceUrl) {
        String canonicalUrl = firstNonBlank(
                attr(doc.selectFirst("link[rel=canonical]"), "href"),
                attr(doc.selectFirst("meta[property=og:url]"), "content"),
                sourceUrl
        );

        String mlItemId = extractProductMlItemId(doc, sourceUrl, canonicalUrl)
                .orElseThrow(() -> new MercadoLivreScraperException(
                        "Não foi possível identificar o código MLB do produto na URL informada."));

        JsonNode productJsonLd = extractProductJsonLd(doc);
        boolean isPdpPage = doc.selectFirst("h1.ui-pdp-title") != null;
        Element featuredCard = !isPdpPage ? doc.selectFirst("div.poly-card, div.andes-card.poly-card") : null;
        Optional<ScrapedProduct> embeddedMatch = findEmbeddedProduct(doc, mlItemId);

        String rawOgTitle = attr(doc.selectFirst("meta[property=og:title]"), "content");
        String titleRaw = firstNonBlank(
                text(doc.selectFirst("h1.ui-pdp-title")),
                productJsonLd != null ? nonBlankText(productJsonLd.path("name")) : null,
                featuredCard != null ? extractCardTitle(featuredCard) : null,
                embeddedMatch.map(ScrapedProduct::titleRaw).orElse(null),
                cleanOgTitle(rawOgTitle),
                cleanOgTitle(doc.title())
        );
        if (titleRaw == null || titleRaw.isBlank()) {
            throw new MercadoLivreScraperException("Não foi possível extrair o título do produto.");
        }

        BigDecimal currentPrice = extractProductCurrentPrice(doc, productJsonLd, featuredCard, embeddedMatch, rawOgTitle)
                .orElseThrow(() -> new MercadoLivreScraperException("Não foi possível extrair o preço atual do produto."));

        BigDecimal originalPrice = extractProductOriginalPrice(doc, productJsonLd, featuredCard, embeddedMatch)
                .filter(orig -> orig.compareTo(currentPrice) > 0)
                .orElse(currentPrice);

        BigDecimal discountPercent = ScrapedProduct.calculateDiscountPercent(originalPrice, currentPrice);

        String imageUrl = upgradeImageResolution(firstNonBlank(
                attr(doc.selectFirst("figure.ui-pdp-gallery__figure img[data-zoom]"), "data-zoom"),
                attr(doc.selectFirst("figure.ui-pdp-gallery__figure img.ui-pdp-image"), "src"),
                attr(doc.selectFirst("img.ui-pdp-image.ui-pdp-gallery__figure__image"), "data-src"),
                attr(doc.selectFirst("meta[property=og:image]"), "content"),
                extractImageFromJsonLd(productJsonLd),
                featuredCard != null ? extractCardImageUrl(featuredCard) : null,
                embeddedMatch.map(ScrapedProduct::imageUrl).orElse(null)
        ));

        String permalink = resolveProductPermalink(doc, canonicalUrl, featuredCard, embeddedMatch, productJsonLd, mlItemId);
        boolean isFull = isPdpPage
                ? detectFullShipping(doc)
                : (featuredCard != null && detectFullShipping(featuredCard))
                || embeddedMatch.map(ScrapedProduct::full).orElse(false);

        return new ScrapedProduct(
                mlItemId,
                truncate(titleRaw, 500),
                currentPrice,
                originalPrice,
                discountPercent,
                imageUrl,
                permalink,
                isFull
        );
    }

    Optional<ScrapedProduct> fetchFromPublicApi(String mlItemId) {
        if (mlItemId == null || mlItemId.isBlank()) {
            return Optional.empty();
        }
        try {
            String body = mercadoLivreRestClient.get()
                    .uri("/items/{id}", mlItemId)
                    .retrieve()
                    .body(String.class);

            if (body == null || body.isBlank()) {
                return Optional.empty();
            }

            JsonNode root = objectMapper.readTree(body);
            if (!root.has("id")) {
                return Optional.empty();
            }

            String title = nonBlankText(root.path("title"));
            Optional<BigDecimal> apiPriceOpt = parseJsonDecimal(root.path("price"))
                    .filter(price -> price.compareTo(BigDecimal.ZERO) > 0);
            if (title == null || apiPriceOpt.isEmpty()) {
                return Optional.empty();
            }

            BigDecimal apiPrice = apiPriceOpt.get();
            BigDecimal apiOriginalPrice = parseJsonDecimal(root.path("original_price"))
                    .filter(orig -> orig.compareTo(apiPrice) > 0)
                    .orElse(apiPrice);

            String apiImage = extractApiImageUrl(root);
            String bestImage = upgradeImageResolution(apiImage);
            String permalink = cleanPermalink(firstNonBlank(
                    nonBlankText(root.path("permalink")),
                    buildCanonicalMlUrl(mlItemId)
            ));
            boolean isFull = "fulfillment".equalsIgnoreCase(
                    root.path("shipping").path("logistic_type").asText(""));
            BigDecimal discount = ScrapedProduct.calculateDiscountPercent(apiOriginalPrice, apiPrice);

            return Optional.of(new ScrapedProduct(
                    normalizeMlItemId(root.path("id").asText(mlItemId)),
                    truncate(title, 500),
                    apiPrice,
                    apiOriginalPrice,
                    discount,
                    bestImage,
                    permalink,
                    isFull
            ));
        } catch (Exception ex) {
            log.debug("Scraper ML: API pública indisponível para {} ({}), usando fallback HTML/JSON-LD",
                    mlItemId, ex.getMessage());
            return Optional.empty();
        }
    }

    private Optional<String> extractProductMlItemId(Document doc, String primaryUrl, String secondaryUrl) {
        Optional<String> fromParams = extractFirstMatch(EXPLICIT_ITEM_ID_PARAM_PATTERN, primaryUrl)
                .or(() -> extractFirstMatch(EXPLICIT_ITEM_ID_PARAM_PATTERN, secondaryUrl));
        if (fromParams.isPresent()) {
            return fromParams;
        }

        Optional<String> fromUrl = extractMlItemId(primaryUrl)
                .or(() -> extractMlItemId(secondaryUrl))
                .or(() -> extractMlItemId(attr(doc.selectFirst("link[rel=canonical]"), "href")))
                .or(() -> extractMlItemId(attr(doc.selectFirst("meta[property=og:url]"), "content")))
                .or(() -> extractMlItemId(attr(doc.selectFirst("meta[name=twitter:app:url:iphone]"), "content")))
                .or(() -> extractMlItemId(attr(doc.selectFirst("input[name=item_id]"), "value")));
        if (fromUrl.isPresent()) {
            return fromUrl;
        }

        String rawHtml = doc.html();
        Optional<String> fromHtmlStructured = extractFirstMatch(EXPLICIT_JSON_ITEM_ID_PATTERN, rawHtml)
                .or(() -> extractFirstMatch(EXPLICIT_ITEM_ID_PARAM_PATTERN, rawHtml))
                .or(() -> extractFirstMatch(METADATA_ID_PATTERN, rawHtml))
                .or(() -> extractFirstMatch(PRODUTO_LINK_MLB_PATTERN, rawHtml));
        if (fromHtmlStructured.isPresent()) {
            return fromHtmlStructured;
        }

        Element internalLink = doc.selectFirst("a[href*='produto.mercadolivre.com.br'], a[href*='/p/MLB']");
        if (internalLink != null) {
            Optional<String> fromLink = extractFirstMatch(EXPLICIT_ITEM_ID_PARAM_PATTERN, internalLink.attr("href"))
                    .or(() -> extractMlItemId(internalLink.attr("href")));
            if (fromLink.isPresent()) {
                return fromLink;
            }
        }

        JsonNode jsonLd = extractProductJsonLd(doc);
        if (jsonLd != null) {
            Optional<String> fromJsonLd = extractMlItemIdFromJsonLdNode(jsonLd);
            if (fromJsonLd.isPresent()) {
                return fromJsonLd;
            }
        }

        return extractMlItemId(rawHtml);
    }

    private Optional<BigDecimal> extractProductCurrentPrice(Document doc,
                                                            JsonNode productJsonLd,
                                                            Element featuredCard,
                                                            Optional<ScrapedProduct> embeddedMatch,
                                                            String rawOgTitle) {
        List<String> selectors = List.of(
                ".ui-pdp-price__second-line .andes-money-amount",
                ".ui-pdp-price__main-container .andes-money-amount:not(.andes-money-amount--previous):not(s)",
                ".poly-card .poly-price__current .andes-money-amount",
                ".poly-price__current .andes-money-amount",
                ".andes-money-amount:not(.andes-money-amount--previous):not(s)",
                "meta[property=product:price:amount]",
                "meta[name=product:price:amount]",
                "meta[itemprop=price]"
        );
        for (String selector : selectors) {
            Element priceElement = doc.selectFirst(selector);
            if (priceElement == null) {
                continue;
            }
            Optional<BigDecimal> parsed = "meta".equalsIgnoreCase(priceElement.tagName())
                    ? parseRawNumber(priceElement.attr("content"))
                    : parseAndesMoneyAmount(priceElement);
            if (parsed.isPresent() && parsed.get().compareTo(BigDecimal.ZERO) > 0) {
                return parsed;
            }
        }

        if (productJsonLd != null) {
            Optional<BigDecimal> ldPrice = extractCurrentPriceFromJsonLd(productJsonLd);
            if (ldPrice.isPresent()) {
                return ldPrice;
            }
        }

        if (featuredCard != null) {
            Optional<BigDecimal> cardPrice = extractCardCurrentPrice(featuredCard);
            if (cardPrice.isPresent()) {
                return cardPrice;
            }
        }

        if (embeddedMatch.isPresent() && embeddedMatch.get().price().compareTo(BigDecimal.ZERO) > 0) {
            return Optional.of(embeddedMatch.get().price());
        }

        Optional<BigDecimal> ogTitlePrice = parsePriceFromOgText(rawOgTitle);
        if (ogTitlePrice.isPresent()) {
            return ogTitlePrice;
        }

        String ogDesc = attr(doc.selectFirst("meta[property=og:description]"), "content");
        return parsePriceFromOgText(ogDesc);
    }

    private Optional<BigDecimal> extractProductOriginalPrice(Document doc,
                                                             JsonNode productJsonLd,
                                                             Element featuredCard,
                                                             Optional<ScrapedProduct> embeddedMatch) {
        List<String> selectors = List.of(
                "s.ui-pdp-price__original-value",
                ".ui-pdp-price__original-value .andes-money-amount",
                ".ui-pdp-price__original-value",
                ".ui-pdp-price__main-container s.andes-money-amount",
                ".poly-card s.andes-money-amount",
                ".poly-card .andes-money-amount--previous"
        );
        for (String selector : selectors) {
            Element originalElement = doc.selectFirst(selector);
            if (originalElement != null) {
                Optional<BigDecimal> parsed = parseAndesMoneyAmount(originalElement);
                if (parsed.isPresent()) {
                    return parsed;
                }
            }
        }

        if (featuredCard != null) {
            Optional<BigDecimal> cardOrig = extractCardOriginalPrice(featuredCard);
            if (cardOrig.isPresent()) {
                return cardOrig;
            }
        }

        if (embeddedMatch.isPresent()) {
            return Optional.of(embeddedMatch.get().originalPrice());
        }

        if (productJsonLd != null) {
            JsonNode offers = firstOfferNode(productJsonLd);
            return parseJsonDecimal(offers.path("highPrice"));
        }

        return Optional.empty();
    }

    private String resolveProductPermalink(Document doc,
                                           String canonicalUrl,
                                           Element featuredCard,
                                           Optional<ScrapedProduct> embeddedMatch,
                                           JsonNode productJsonLd,
                                           String mlItemId) {
        if (canonicalUrl != null && !canonicalUrl.isBlank() && !canonicalUrl.contains("/social/")) {
            return cleanPermalink(canonicalUrl);
        }
        if (featuredCard != null) {
            Element titleLink = selectCardTitleLink(featuredCard);
            String href = titleLink != null ? firstNonBlank(titleLink.absUrl("href"), titleLink.attr("href")) : null;
            if (href != null && !href.isBlank() && !href.contains("/social/")) {
                return cleanPermalink(href);
            }
        }
        if (embeddedMatch.isPresent() && !embeddedMatch.get().permalink().isBlank()) {
            return embeddedMatch.get().permalink();
        }
        if (productJsonLd != null) {
            String ldUrl = firstNonBlank(
                    nonBlankText(productJsonLd.path("url")),
                    nonBlankText(firstOfferNode(productJsonLd).path("url"))
            );
            if (ldUrl != null) {
                return cleanPermalink(ldUrl);
            }
        }
        Element internalLink = doc.selectFirst("a[href*='produto.mercadolivre.com.br'], a[href*='/p/MLB']");
        if (internalLink != null) {
            String href = firstNonBlank(internalLink.absUrl("href"), internalLink.attr("href"));
            if (href != null && !href.isBlank()) {
                return cleanPermalink(href);
            }
        }
        return buildCanonicalMlUrl(mlItemId);
    }

    private Optional<ScrapedProduct> extractCard(Element card) {
        Element titleLink = selectCardTitleLink(card);
        String rawHref = titleLink != null ? firstNonBlank(titleLink.absUrl("href"), titleLink.attr("href")) : "";

        String titleRaw = extractCardTitle(card);
        if (titleRaw == null || titleRaw.isBlank()) {
            return Optional.empty();
        }

        Optional<String> mlItemIdOpt = extractFirstMatch(EXPLICIT_ITEM_ID_PARAM_PATTERN, rawHref)
                .or(() -> extractMlItemId(rawHref))
                .or(() -> extractMlItemId(card.attr("data-item-id")))
                .or(() -> extractMlItemId(card.attr("data-id")))
                .or(() -> extractMlItemId(card.id()))
                .or(() -> extractMlItemId(card.html()));

        if (mlItemIdOpt.isEmpty()) {
            return Optional.empty();
        }
        String mlItemId = mlItemIdOpt.get();

        Optional<BigDecimal> currentPriceOpt = extractCardCurrentPrice(card);
        if (currentPriceOpt.isEmpty() || currentPriceOpt.get().compareTo(BigDecimal.ZERO) <= 0) {
            return Optional.empty();
        }
        BigDecimal currentPrice = currentPriceOpt.get();

        BigDecimal originalPrice = extractCardOriginalPrice(card)
                .filter(orig -> orig.compareTo(currentPrice) > 0)
                .orElse(currentPrice);

        BigDecimal discountPercent = ScrapedProduct.calculateDiscountPercent(originalPrice, currentPrice);
        String imageUrl = upgradeImageResolution(extractCardImageUrl(card));

        String permalink = cleanPermalink(rawHref);
        if (permalink.isBlank() || permalink.contains("click1.mercadolivre")) {
            permalink = buildCanonicalMlUrl(mlItemId);
        }

        boolean isFull = detectFullShipping(card);

        return Optional.of(new ScrapedProduct(
                mlItemId,
                truncate(titleRaw.trim(), 500),
                currentPrice,
                originalPrice,
                discountPercent,
                imageUrl,
                permalink,
                isFull
        ));
    }

    private Element selectCardTitleLink(Element card) {
        return card.selectFirst(
                "a.poly-component__title, .poly-component__title a, a.ui-search-link__title-card, a.ui-search-item__group__element, a.promotion-item__link-container, a[href*='mercadolivre.com.br']");
    }

    private String extractCardTitle(Element card) {
        Element titleLink = selectCardTitleLink(card);
        return firstNonBlank(
                text(card.selectFirst(".poly-component__title")),
                text(card.selectFirst(".ui-search-item__title")),
                text(card.selectFirst(".promotion-item__title")),
                text(titleLink),
                attr(card.selectFirst("img"), "alt")
        );
    }

    private Optional<ScrapedProduct> findEmbeddedProduct(Document doc, String targetMlItemId) {
        List<ScrapedProduct> embedded = extractProductsFromEmbeddedState(doc);
        if (embedded.isEmpty()) {
            return Optional.empty();
        }
        for (ScrapedProduct product : embedded) {
            if (product.mlItemId().equalsIgnoreCase(targetMlItemId)) {
                return Optional.of(product);
            }
        }
        return Optional.of(embedded.get(0));
    }

    private List<ScrapedProduct> extractProductsFromEmbeddedState(Document doc) {
        Map<String, ScrapedProduct> collected = new LinkedHashMap<>();

        for (Element script : doc.select("script")) {
            String raw = scriptData(script);
            if (raw.isBlank()) {
                continue;
            }

            if ("__PRELOADED_STATE__".equals(script.id()) && raw.trim().startsWith("{")) {
                parseEmbeddedJsonRoot(raw.trim(), collected);
                continue;
            }

            if (raw.contains("__PRELOADED_STATE__")) {
                extractAssignedJsonObject(raw, "__PRELOADED_STATE__")
                        .ifPresent(json -> parseEmbeddedJsonRoot(json, collected));
            }

            int searchFrom = 0;
            while (true) {
                int markerIdx = raw.indexOf("\"polycards\"", searchFrom);
                if (markerIdx < 0) {
                    break;
                }
                int arrayStart = raw.indexOf('[', markerIdx + "\"polycards\"".length());
                if (arrayStart < 0) {
                    break;
                }
                Optional<String> arrJsonOpt = extractBalancedJson(raw, arrayStart, '[', ']');
                if (arrJsonOpt.isPresent()) {
                    String arrJson = arrJsonOpt.get();
                    parsePolycardsArrayJson(arrJson, collected);
                    searchFrom = arrayStart + arrJson.length();
                } else {
                    searchFrom = markerIdx + "\"polycards\"".length();
                }
            }
        }

        return new ArrayList<>(collected.values());
    }

    private void parseEmbeddedJsonRoot(String json, Map<String, ScrapedProduct> collected) {
        try {
            JsonNode root = objectMapper.readTree(json);
            collectProductsFromJsonTree(root, collected, 0);
        } catch (Exception ex) {
            log.debug("Scraper ML: ignorando __PRELOADED_STATE__ inválido: {}", ex.getMessage());
        }
    }

    private void parsePolycardsArrayJson(String arrJson, Map<String, ScrapedProduct> collected) {
        try {
            JsonNode arrayNode = objectMapper.readTree(arrJson);
            if (arrayNode.isArray()) {
                for (JsonNode item : arrayNode) {
                    parsePolycardJsonNode(item).ifPresent(p -> collected.putIfAbsent(p.mlItemId(), p));
                }
            }
        } catch (Exception ex) {
            log.debug("Scraper ML: ignorando bloco polycards inválido: {}", ex.getMessage());
        }
    }

    private void collectProductsFromJsonTree(JsonNode node, Map<String, ScrapedProduct> collected, int depth) {
        if (node == null || node.isNull() || depth > 10) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode element : node) {
                collectProductsFromJsonTree(element, collected, depth + 1);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }

        if (node.has("metadata") && node.has("components")) {
            parsePolycardJsonNode(node).ifPresent(p -> collected.putIfAbsent(p.mlItemId(), p));
        } else if (node.has("id") && node.has("title") && (node.has("price") || node.has("prices") || node.has("sale_price"))) {
            parseClassicResultJsonNode(node).ifPresent(p -> collected.putIfAbsent(p.mlItemId(), p));
        }

        node.fields().forEachRemaining(entry -> {
            String key = entry.getKey();
            JsonNode value = entry.getValue();
            if (value.isContainerNode() && !isIgnorableJsonKey(key)) {
                collectProductsFromJsonTree(value, collected, depth + 1);
            }
        });
    }

    private static boolean isIgnorableJsonKey(String key) {
        return "translations".equals(key) || "styles".equals(key) || "signal_configs".equals(key);
    }

    private Optional<ScrapedProduct> parsePolycardJsonNode(JsonNode cardNode) {
        JsonNode metadata = cardNode.path("metadata");
        String mlItemId = firstNonBlank(
                nonBlankText(metadata.path("id")),
                nonBlankText(metadata.path("signal").path("item_id"))
        );
        Optional<String> normalizedIdOpt = extractMlItemId(mlItemId);
        if (normalizedIdOpt.isEmpty()) {
            return Optional.empty();
        }
        String normalizedId = normalizedIdOpt.get();

        String title = null;
        BigDecimal currentPrice = null;
        BigDecimal originalPrice = null;
        boolean isFull = false;

        JsonNode components = cardNode.path("components");
        if (components.isArray()) {
            for (JsonNode comp : components) {
                String type = comp.path("type").asText("");
                if ("title".equals(type)) {
                    title = nonBlankText(comp.path("title").path("text"));
                } else if ("price".equals(type)) {
                    JsonNode priceObj = comp.path("price");
                    currentPrice = parseJsonDecimal(priceObj.path("current_price").path("value")).orElse(null);
                    originalPrice = parseJsonDecimal(priceObj.path("previous_price").path("value")).orElse(null);
                } else if ("shipping".equals(type) || "shipping_v2".equals(type)) {
                    String shippingText = comp.toString().toLowerCase(Locale.ROOT);
                    if (shippingText.contains("full") || shippingText.contains("fulfillment")) {
                        isFull = true;
                    }
                }
            }
        }

        if (title == null || currentPrice == null || currentPrice.compareTo(BigDecimal.ZERO) <= 0) {
            return Optional.empty();
        }
        if (originalPrice == null || originalPrice.compareTo(currentPrice) <= 0) {
            originalPrice = currentPrice;
        }

        String rawUrl = nonBlankText(metadata.path("url"));
        String permalink = normalizeEmbeddedUrl(rawUrl, normalizedId);

        String imageUrl = "";
        JsonNode pictures = cardNode.path("pictures").path("pictures");
        if (pictures.isArray() && !pictures.isEmpty()) {
            JsonNode firstPic = pictures.get(0);
            String picUrl = firstNonBlank(
                    nonBlankText(firstPic.path("secure_url")),
                    nonBlankText(firstPic.path("url"))
            );
            if (picUrl != null) {
                imageUrl = upgradeImageResolution(picUrl);
            } else {
                String picId = nonBlankText(firstPic.path("id"));
                if (picId != null) {
                    imageUrl = "https://http2.mlstatic.com/D_NQ_NP_" + picId + "-O.jpg";
                }
            }
        }

        BigDecimal discount = ScrapedProduct.calculateDiscountPercent(originalPrice, currentPrice);
        return Optional.of(new ScrapedProduct(
                normalizedId,
                truncate(title, 500),
                currentPrice.setScale(2, RoundingMode.HALF_UP),
                originalPrice.setScale(2, RoundingMode.HALF_UP),
                discount,
                imageUrl,
                permalink,
                isFull
        ));
    }

    private Optional<ScrapedProduct> parseClassicResultJsonNode(JsonNode itemNode) {
        Optional<String> mlItemIdOpt = extractMlItemId(nonBlankText(itemNode.path("id")));
        if (mlItemIdOpt.isEmpty()) {
            return Optional.empty();
        }
        String mlItemId = mlItemIdOpt.get();

        String title = nonBlankText(itemNode.path("title"));
        if (title == null) {
            return Optional.empty();
        }

        Optional<BigDecimal> priceOpt = parseJsonDecimal(itemNode.path("price"))
                .or(() -> parseJsonDecimal(itemNode.path("sale_price").path("amount")))
                .or(() -> extractPriceFromPricesArray(itemNode.path("prices").path("prices"), "amount"));
        if (priceOpt.isEmpty() || priceOpt.get().compareTo(BigDecimal.ZERO) <= 0) {
            return Optional.empty();
        }
        BigDecimal currentPrice = priceOpt.get();

        BigDecimal originalPrice = parseJsonDecimal(itemNode.path("original_price"))
                .or(() -> parseJsonDecimal(itemNode.path("sale_price").path("regular_amount")))
                .or(() -> extractPriceFromPricesArray(itemNode.path("prices").path("prices"), "regular_amount"))
                .filter(orig -> orig.compareTo(currentPrice) > 0)
                .orElse(currentPrice);

        String permalink = normalizeEmbeddedUrl(nonBlankText(itemNode.path("permalink")), mlItemId);
        String imageUrl = upgradeImageResolution(firstNonBlank(
                extractApiImageUrl(itemNode),
                nonBlankText(itemNode.path("thumbnail"))
        ));

        JsonNode shipping = itemNode.path("shipping");
        boolean isFull = "fulfillment".equalsIgnoreCase(shipping.path("logistic_type").asText(""))
                || shipping.path("tags").toString().toLowerCase(Locale.ROOT).contains("fulfillment");

        BigDecimal discount = ScrapedProduct.calculateDiscountPercent(originalPrice, currentPrice);
        return Optional.of(new ScrapedProduct(
                mlItemId,
                truncate(title, 500),
                currentPrice,
                originalPrice,
                discount,
                imageUrl,
                permalink,
                isFull
        ));
    }

    private List<ScrapedProduct> extractProductsFromJsonLd(Document doc) {
        Map<String, ScrapedProduct> collected = new LinkedHashMap<>();
        for (Element script : doc.select("script[type=application/ld+json]")) {
            String json = scriptData(script);
            if (json.isBlank()) {
                continue;
            }
            try {
                JsonNode root = objectMapper.readTree(json);
                collectJsonLdProducts(root, collected);
            } catch (Exception ignored) {
                // Ignore malformed JSON-LD blocks
            }
        }
        return new ArrayList<>(collected.values());
    }

    private void collectJsonLdProducts(JsonNode node, Map<String, ScrapedProduct> collected) {
        if (node == null || node.isNull()) {
            return;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                collectJsonLdProducts(item, collected);
            }
            return;
        }
        if (!node.isObject()) {
            return;
        }

        if (node.has("@graph")) {
            collectJsonLdProducts(node.get("@graph"), collected);
        }

        String type = node.path("@type").asText("");
        if ("ItemList".equalsIgnoreCase(type)) {
            JsonNode elements = node.path("itemListElement");
            if (elements.isArray()) {
                for (JsonNode listItem : elements) {
                    JsonNode inner = listItem.has("item") ? listItem.get("item") : listItem;
                    collectJsonLdProducts(inner, collected);
                }
            }
            return;
        }

        if ("Product".equalsIgnoreCase(type)) {
            parseProductFromJsonLdNode(node).ifPresent(p -> collected.putIfAbsent(p.mlItemId(), p));
        }
    }

    private Optional<ScrapedProduct> parseProductFromJsonLdNode(JsonNode node) {
        Optional<String> mlItemIdOpt = extractMlItemIdFromJsonLdNode(node);
        if (mlItemIdOpt.isEmpty()) {
            return Optional.empty();
        }
        String mlItemId = mlItemIdOpt.get();

        String title = nonBlankText(node.path("name"));
        Optional<BigDecimal> currentPriceOpt = extractCurrentPriceFromJsonLd(node);
        if (title == null || currentPriceOpt.isEmpty()) {
            return Optional.empty();
        }
        BigDecimal currentPrice = currentPriceOpt.get();
        BigDecimal originalPrice = parseJsonDecimal(firstOfferNode(node).path("highPrice"))
                .filter(orig -> orig.compareTo(currentPrice) > 0)
                .orElse(currentPrice);

        String permalink = normalizeEmbeddedUrl(firstNonBlank(
                nonBlankText(node.path("url")),
                nonBlankText(firstOfferNode(node).path("url"))
        ), mlItemId);

        String imageUrl = upgradeImageResolution(extractImageFromJsonLd(node));
        BigDecimal discount = ScrapedProduct.calculateDiscountPercent(originalPrice, currentPrice);

        return Optional.of(new ScrapedProduct(
                mlItemId,
                truncate(title, 500),
                currentPrice,
                originalPrice,
                discount,
                imageUrl,
                permalink,
                false
        ));
    }

    private Optional<String> extractMlItemIdFromJsonLdNode(JsonNode node) {
        return extractMlItemId(nonBlankText(node.path("sku")))
                .or(() -> extractMlItemId(nonBlankText(node.path("productID"))))
                .or(() -> extractMlItemId(nonBlankText(node.path("url"))))
                .or(() -> extractMlItemId(nonBlankText(firstOfferNode(node).path("url"))))
                .or(() -> extractMlItemId(nonBlankText(node.path("@id"))));
    }

    private Optional<BigDecimal> extractCurrentPriceFromJsonLd(JsonNode productNode) {
        JsonNode offers = firstOfferNode(productNode);
        return parseJsonDecimal(offers.path("price"))
                .or(() -> parseJsonDecimal(offers.path("lowPrice")))
                .or(() -> parseJsonDecimal(offers.path("priceSpecification").path("price")))
                .filter(p -> p.compareTo(BigDecimal.ZERO) > 0);
    }

    private JsonNode firstOfferNode(JsonNode productNode) {
        JsonNode offers = productNode.path("offers");
        if (offers.isArray() && !offers.isEmpty()) {
            return offers.get(0);
        }
        return offers;
    }

    private Document fetchDocument(String url) throws IOException {
        return connect(url).get();
    }

    private Connection connect(String url) {
        return Jsoup.connect(url)
                .userAgent(properties.scraper().userAgent())
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,image/avif,image/webp,*/*;q=0.8")
                .header("Accept-Language", "pt-BR,pt;q=0.9")
                .header("Cache-Control", "max-age=0")
                .header("Upgrade-Insecure-Requests", "1")
                .timeout(properties.scraper().timeoutMs())
                .followRedirects(true)
                .ignoreContentType(false);
    }

    private Optional<BigDecimal> extractCardCurrentPrice(Element card) {
        List<String> selectors = List.of(
                ".poly-price__current .andes-money-amount",
                ".ui-search-price__second-line .andes-money-amount",
                ".promotion-item__price",
                ".andes-money-amount:not(.andes-money-amount--previous):not(s)"
        );
        for (String selector : selectors) {
            Element candidate = card.selectFirst(selector);
            if (candidate != null) {
                Optional<BigDecimal> parsed = parseAndesMoneyAmount(candidate);
                if (parsed.isPresent()) {
                    return parsed;
                }
            }
        }
        return Optional.empty();
    }

    private Optional<BigDecimal> extractCardOriginalPrice(Element card) {
        List<String> selectors = List.of(
                "s.andes-money-amount",
                ".andes-money-amount--previous",
                ".ui-search-price__original-value .andes-money-amount",
                ".ui-search-price__original-value",
                ".promotion-item__oldprice"
        );
        for (String selector : selectors) {
            Element candidate = card.selectFirst(selector);
            if (candidate != null) {
                Optional<BigDecimal> parsed = parseAndesMoneyAmount(candidate);
                if (parsed.isPresent()) {
                    return parsed;
                }
            }
        }
        return Optional.empty();
    }

    private Optional<BigDecimal> parseAndesMoneyAmount(Element element) {
        Element fractionEl = element.selectFirst(".andes-money-amount__fraction");
        if (fractionEl != null) {
            String fractionDigits = fractionEl.text().replaceAll("[^0-9]", "");
            if (!fractionDigits.isBlank()) {
                Element centsEl = element.selectFirst(".andes-money-amount__cents");
                String centsDigits = centsEl != null ? centsEl.text().replaceAll("[^0-9]", "") : "00";
                if (centsDigits.isBlank()) {
                    centsDigits = "00";
                } else if (centsDigits.length() == 1) {
                    centsDigits = centsDigits + "0";
                } else if (centsDigits.length() > 2) {
                    centsDigits = centsDigits.substring(0, 2);
                }
                return Optional.of(new BigDecimal(fractionDigits + "." + centsDigits).setScale(2, RoundingMode.HALF_UP));
            }
        }

        return parseBrazilianPriceText(element.text());
    }

    private Optional<BigDecimal> parsePriceFromOgText(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        Matcher matcher = OG_PRICE_PATTERN.matcher(text);
        if (matcher.find()) {
            return buildBigDecimal(matcher.group(1), matcher.group(2));
        }
        return Optional.empty();
    }

    private Optional<BigDecimal> parseBrazilianPriceText(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        Matcher matcher = PRICE_NUMBER_PATTERN.matcher(text);
        if (matcher.find()) {
            return buildBigDecimal(matcher.group(1), matcher.group(2));
        }
        return Optional.empty();
    }

    private Optional<BigDecimal> buildBigDecimal(String integerGroup, String decimalGroup) {
        String intPart = integerGroup.replace(".", "");
        String decPart = decimalGroup;
        if (decPart == null || decPart.isBlank()) {
            decPart = "00";
        } else if (decPart.length() == 1) {
            decPart = decPart + "0";
        }
        try {
            return Optional.of(new BigDecimal(intPart + "." + decPart).setScale(2, RoundingMode.HALF_UP));
        } catch (NumberFormatException ignored) {
            return Optional.empty();
        }
    }

    private Optional<BigDecimal> parseRawNumber(String value) {
        if (value == null || value.isBlank()) {
            return Optional.empty();
        }
        try {
            return Optional.of(new BigDecimal(value.trim().replace(",", ".")).setScale(2, RoundingMode.HALF_UP));
        } catch (NumberFormatException ignored) {
            return Optional.empty();
        }
    }

    private Optional<BigDecimal> parseJsonDecimal(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return Optional.empty();
        }
        if (node.isNumber()) {
            return Optional.of(node.decimalValue().setScale(2, RoundingMode.HALF_UP));
        }
        return parseRawNumber(node.asText());
    }

    private Optional<BigDecimal> extractPriceFromPricesArray(JsonNode pricesArray, String field) {
        if (!pricesArray.isArray()) {
            return Optional.empty();
        }
        for (JsonNode priceEntry : pricesArray) {
            Optional<BigDecimal> val = parseJsonDecimal(priceEntry.path(field));
            if (val.isPresent() && val.get().compareTo(BigDecimal.ZERO) > 0) {
                return val;
            }
        }
        return Optional.empty();
    }

    private String extractApiImageUrl(JsonNode root) {
        JsonNode pictures = root.path("pictures");
        if (pictures.isArray() && !pictures.isEmpty()) {
            String picUrl = firstNonBlank(
                    nonBlankText(pictures.get(0).path("secure_url")),
                    nonBlankText(pictures.get(0).path("url"))
            );
            if (picUrl != null) {
                return picUrl;
            }
        }
        return firstNonBlank(
                nonBlankText(root.path("secure_thumbnail")),
                nonBlankText(root.path("thumbnail"))
        );
    }

    private String extractCardImageUrl(Element card) {
        Elements images = card.select("img");
        for (Element img : images) {
            String candidate = firstNonBlank(img.attr("data-src"), img.attr("data-lazy-src"), img.attr("src"));
            if (candidate != null && !candidate.isBlank() && !candidate.startsWith("data:image")) {
                return candidate;
            }
        }
        return "";
    }

    private boolean detectFullShipping(Element container) {
        if (container.selectFirst(
                "svg[aria-label*='Full' i], " +
                        "svg[aria-label*='FULL'], " +
                        "[class*='fulfillment' i], " +
                        ".poly-shipping--full, " +
                        ".ui-pdp-icon--full, " +
                        "use[href*='full' i], " +
                        "use[xlink\\:href*='full' i]"
        ) != null) {
            return true;
        }
        String text = container.text();
        return text.contains("Enviado pelo FULL")
                || text.contains("Enviado pelo  FULL")
                || Pattern.compile("\\bFULL\\b").matcher(text).find();
    }

    private JsonNode extractProductJsonLd(Document doc) {
        for (Element script : doc.select("script[type=application/ld+json]")) {
            String json = scriptData(script);
            if (json.isBlank()) {
                continue;
            }
            try {
                JsonNode node = objectMapper.readTree(json);
                JsonNode found = findFirstProductJsonLdNode(node);
                if (found != null) {
                    return found;
                }
            } catch (Exception ignored) {
                // Ignore malformed third-party JSON-LD blocks
            }
        }
        return null;
    }

    private JsonNode findFirstProductJsonLdNode(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isArray()) {
            for (JsonNode item : node) {
                JsonNode found = findFirstProductJsonLdNode(item);
                if (found != null) {
                    return found;
                }
            }
            return null;
        }
        if (!node.isObject()) {
            return null;
        }
        if ("Product".equalsIgnoreCase(node.path("@type").asText())) {
            return node;
        }
        if (node.has("@graph")) {
            return findFirstProductJsonLdNode(node.get("@graph"));
        }
        return null;
    }

    private String extractImageFromJsonLd(JsonNode jsonLd) {
        if (jsonLd == null) {
            return null;
        }
        JsonNode imageNode = jsonLd.path("image");
        if (imageNode.isTextual()) {
            return imageNode.asText();
        }
        if (imageNode.isArray() && !imageNode.isEmpty()) {
            return imageNode.get(0).asText();
        }
        return null;
    }

    private Optional<String> extractAssignedJsonObject(String script, String marker) {
        int markerIdx = script.indexOf(marker);
        if (markerIdx < 0) {
            return Optional.empty();
        }
        int startIdx = script.indexOf('{', markerIdx);
        return extractBalancedJson(script, startIdx, '{', '}');
    }

    private Optional<String> extractBalancedJson(String text, int startIdx, char openChar, char closeChar) {
        if (startIdx < 0 || startIdx >= text.length() || text.charAt(startIdx) != openChar) {
            return Optional.empty();
        }
        int depth = 0;
        boolean inString = false;
        boolean escaped = false;
        for (int i = startIdx; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (escaped) {
                escaped = false;
                continue;
            }
            if (ch == '\\' && inString) {
                escaped = true;
                continue;
            }
            if (ch == '"') {
                inString = !inString;
                continue;
            }
            if (!inString) {
                if (ch == openChar) {
                    depth++;
                } else if (ch == closeChar) {
                    depth--;
                    if (depth == 0) {
                        return Optional.of(text.substring(startIdx, i + 1));
                    }
                }
            }
        }
        return Optional.empty();
    }

    private static boolean isSuspiciousTrafficGate(Document doc) {
        String html = doc.html();
        return html.contains("suspicious-traffic-frontend") || html.contains("/gz/account-verification");
    }

    private static String scriptData(Element script) {
        String data = script.data();
        if (data != null && !data.isBlank()) {
            return data;
        }
        StringBuilder sb = new StringBuilder();
        for (DataNode node : script.dataNodes()) {
            sb.append(node.getWholeData());
        }
        return sb.toString();
    }

    public static String formatSearchTerm(String term) {
        String normalized = Normalizer.normalize(term.trim(), Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9\\s-]", " ")
                .trim()
                .replaceAll("\\s+", "-");
        return URLEncoder.encode(normalized, StandardCharsets.UTF_8);
    }

    public static Optional<String> extractMlItemId(String input) {
        if (input == null || input.isBlank()) {
            return Optional.empty();
        }
        Matcher matcher = MLB_ID_PATTERN.matcher(input);
        if (matcher.find()) {
            return Optional.of("MLB" + matcher.group(2));
        }
        return Optional.empty();
    }

    private static Optional<String> extractFirstMatch(Pattern pattern, String input) {
        if (input == null || input.isBlank()) {
            return Optional.empty();
        }
        Matcher matcher = pattern.matcher(input);
        if (matcher.find()) {
            return Optional.of(normalizeMlItemId(matcher.group(1)));
        }
        return Optional.empty();
    }

    private static String normalizeMlItemId(String rawId) {
        return rawId.toUpperCase(Locale.ROOT).replace("-", "");
    }

    public static String upgradeImageResolution(String imageUrl) {
        if (imageUrl == null || imageUrl.isBlank()) {
            return "";
        }
        String trimmed = imageUrl.trim();
        if (trimmed.startsWith("//")) {
            trimmed = "https:" + trimmed;
        }
        Matcher matcher = IMAGE_VARIANT_PATTERN.matcher(trimmed);
        if (matcher.find()) {
            String extension = matcher.group(2).toLowerCase(Locale.ROOT);
            String targetExtension = ".webp".equals(extension) ? ".jpg" : extension;
            return matcher.replaceFirst("-O" + targetExtension);
        }
        return trimmed;
    }

    public static String cleanPermalink(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return "";
        }
        String trimmed = rawUrl.trim();
        try {
            URI uri = URI.create(trimmed);
            if (uri.getScheme() == null || uri.getHost() == null) {
                return trimmed.split("[?#]")[0];
            }
            return new URI(uri.getScheme(), uri.getAuthority(), uri.getPath(), null, null).toString();
        } catch (Exception ex) {
            return trimmed.split("[?#]")[0];
        }
    }

    private static String normalizeEmbeddedUrl(String rawUrl, String mlItemId) {
        if (rawUrl == null || rawUrl.isBlank()) {
            return buildCanonicalMlUrl(mlItemId);
        }
        String candidate = rawUrl.trim();
        if (!candidate.startsWith("http://") && !candidate.startsWith("https://")) {
            candidate = "https://" + candidate.replaceFirst("^/+", "");
        }
        return cleanPermalink(candidate);
    }

    private static String cleanOgTitle(String rawTitle) {
        if (rawTitle == null || rawTitle.isBlank()) {
            return null;
        }
        return rawTitle
                .replaceAll("\\s*\\|\\s*MercadoLivre.*$", "")
                .replaceAll("\\s*[-–]\\s*R\\$\\s*[\\d.,]+.*$", "")
                .trim();
    }

    private static String buildCanonicalMlUrl(String mlItemId) {
        String formatted = mlItemId.replaceFirst("^(MLB)(\\d+)$", "$1-$2");
        return "https://produto.mercadolivre.com.br/" + formatted;
    }

    private static String text(Element el) {
        return el != null ? el.text().trim() : null;
    }

    private static String attr(Element el, String attribute) {
        return el != null ? el.attr(attribute).trim() : null;
    }

    private static String nonBlankText(JsonNode node) {
        if (node == null || node.isMissingNode() || node.isNull()) {
            return null;
        }
        String value = node.asText(null);
        return (value != null && !value.isBlank()) ? value.trim() : null;
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return null;
    }

    private static String truncate(String value, int maxLength) {
        if (value == null) {
            return "";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
