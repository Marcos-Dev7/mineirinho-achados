package br.com.mineirinho.achados.scraper;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.dto.ScrapedProduct;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Connection;
import org.jsoup.Jsoup;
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

    private static final Pattern MLB_ID_PATTERN = Pattern.compile("(MLB)-?(\\d{6,15})", Pattern.CASE_INSENSITIVE);
    private static final Pattern IMAGE_VARIANT_PATTERN = Pattern.compile("-(I|V|W|S)(\\.jpg|\\.jpeg|\\.webp)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern PRICE_NUMBER_PATTERN = Pattern.compile("(\\d{1,3}(?:\\.\\d{3})*|\\d+)(?:,(\\d{1,2}))?");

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
            log.info("Scraper ML: termo='{}' retornou {} produtos válidos", term, products.size());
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
            log.info("Scraper ML: página de ofertas retornou {} produtos válidos", products.size());
            return products;
        } catch (IOException ex) {
            log.warn("Scraper ML: falha ao coletar ofertas ({}): {}", ML_DEALS_URL, ex.getMessage());
            return List.of();
        }
    }

    public ScrapedProduct scrapeProductPage(String rawUrl) {
        if (rawUrl == null || rawUrl.isBlank()) {
            throw new MercadoLivreScraperException("URL do produto não informada.");
        }
        String trimmedUrl = rawUrl.trim();
        log.info("Scraper ML: extraindo página individual {}", trimmedUrl);
        try {
            Connection.Response response = connect(trimmedUrl).execute();
            String finalUrl = response.url() != null ? response.url().toString() : trimmedUrl;
            Document doc = response.parse();
            ScrapedProduct parsed = parseProductDocument(doc, finalUrl);
            return tryEnrichWithPublicApi(parsed);
        } catch (IOException ex) {
            throw new MercadoLivreScraperException("Não foi possível acessar a página do Mercado Livre: " + ex.getMessage(), ex);
        }
    }

    public List<ScrapedProduct> parseListingDocument(Document doc) {
        Map<String, ScrapedProduct> uniqueByItemId = new LinkedHashMap<>();

        Elements cards = doc.select("li.ui-search-layout__item, div.ui-search-layout__item, div.poly-card, li.promotion-item, div.andes-card.poly-card");
        for (Element card : cards) {
            // Avoid double-parsing a poly-card inside an already-selected ui-search-layout__item
            if (card.hasClass("poly-card") && card.closest(".ui-search-layout__item") != null
                    && !doc.select("li.ui-search-layout__item, div.ui-search-layout__item").isEmpty()) {
                continue;
            }
            extractCard(card).ifPresent(product -> uniqueByItemId.putIfAbsent(product.mlItemId(), product));
        }

        return new ArrayList<>(uniqueByItemId.values());
    }

    public ScrapedProduct parseProductDocument(Document doc, String sourceUrl) {
        String canonicalUrl = firstNonBlank(
                attr(doc.selectFirst("link[rel=canonical]"), "href"),
                attr(doc.selectFirst("meta[property=og:url]"), "content"),
                sourceUrl
        );
        String cleanPermalink = cleanPermalink(canonicalUrl);

        String mlItemId = extractMlItemId(sourceUrl)
                .or(() -> extractMlItemId(canonicalUrl))
                .or(() -> extractMlItemId(attr(doc.selectFirst("meta[name=twitter:app:url:iphone]"), "content")))
                .or(() -> extractMlItemId(attr(doc.selectFirst("input[name=item_id]"), "value")))
                .or(() -> extractMlItemId(doc.html()))
                .orElseThrow(() -> new MercadoLivreScraperException(
                        "Não foi possível identificar o código MLB do produto na URL informada."));

        JsonNode jsonLd = extractProductJsonLd(doc);

        String titleRaw = firstNonBlank(
                text(doc.selectFirst("h1.ui-pdp-title")),
                jsonLd != null ? jsonLd.path("name").asText(null) : null,
                attr(doc.selectFirst("meta[property=og:title]"), "content"),
                doc.title()
        );
        if (titleRaw == null || titleRaw.isBlank()) {
            throw new MercadoLivreScraperException("Não foi possível extrair o título do produto.");
        }
        titleRaw = titleRaw.replaceAll("\\s*\\|\\s*MercadoLivre.*$", "").trim();

        BigDecimal currentPrice = extractPdpCurrentPrice(doc, jsonLd)
                .orElseThrow(() -> new MercadoLivreScraperException("Não foi possível extrair o preço atual do produto."));

        BigDecimal originalPrice = extractPdpOriginalPrice(doc)
                .filter(orig -> orig.compareTo(currentPrice) > 0)
                .orElse(currentPrice);

        BigDecimal discountPercent = ScrapedProduct.calculateDiscountPercent(originalPrice, currentPrice);

        String imageUrl = upgradeImageResolution(firstNonBlank(
                attr(doc.selectFirst("figure.ui-pdp-gallery__figure img[data-zoom]"), "data-zoom"),
                attr(doc.selectFirst("figure.ui-pdp-gallery__figure img.ui-pdp-image"), "src"),
                attr(doc.selectFirst("img.ui-pdp-image.ui-pdp-gallery__figure__image"), "data-src"),
                attr(doc.selectFirst("meta[property=og:image]"), "content"),
                extractImageFromJsonLd(jsonLd)
        ));

        boolean isFull = detectFullShipping(doc);

        return new ScrapedProduct(
                mlItemId,
                truncate(titleRaw, 500),
                currentPrice,
                originalPrice,
                discountPercent,
                imageUrl,
                cleanPermalink,
                isFull
        );
    }

    private Optional<ScrapedProduct> extractCard(Element card) {
        Element titleLink = card.selectFirst(
                "a.poly-component__title, .poly-component__title a, a.ui-search-link__title-card, a.ui-search-item__group__element, a.promotion-item__link-container, a[href*='mercadolivre.com.br']"
        );

        String rawHref = titleLink != null ? titleLink.absUrl("href") : "";
        if (rawHref.isBlank() && titleLink != null) {
            rawHref = titleLink.attr("href");
        }

        String titleRaw = firstNonBlank(
                text(card.selectFirst(".poly-component__title")),
                text(card.selectFirst(".ui-search-item__title")),
                text(card.selectFirst(".promotion-item__title")),
                text(titleLink),
                attr(card.selectFirst("img"), "alt")
        );

        if (titleRaw == null || titleRaw.isBlank()) {
            return Optional.empty();
        }

        Optional<String> mlItemIdOpt = extractMlItemId(rawHref)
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

    private ScrapedProduct tryEnrichWithPublicApi(ScrapedProduct scraped) {
        try {
            String body = mercadoLivreRestClient.get()
                    .uri("/items/{id}", scraped.mlItemId())
                    .retrieve()
                    .body(String.class);

            if (body == null || body.isBlank()) {
                return scraped;
            }

            JsonNode root = objectMapper.readTree(body);
            if (!root.has("id")) {
                return scraped;
            }

            String title = firstNonBlank(root.path("title").asText(null), scraped.titleRaw());
            BigDecimal apiPrice = parseJsonDecimal(root.path("price")).orElse(scraped.price());
            BigDecimal apiOriginalPrice = parseJsonDecimal(root.path("original_price"))
                    .filter(orig -> orig.compareTo(apiPrice) > 0)
                    .orElse(scraped.originalPrice().compareTo(apiPrice) > 0 ? scraped.originalPrice() : apiPrice);

            String apiImage = null;
            JsonNode pictures = root.path("pictures");
            if (pictures.isArray() && !pictures.isEmpty()) {
                apiImage = firstNonBlank(
                        pictures.get(0).path("secure_url").asText(null),
                        pictures.get(0).path("url").asText(null)
                );
            }
            if (apiImage == null || apiImage.isBlank()) {
                apiImage = root.path("secure_thumbnail").asText(null);
            }

            String bestImage = upgradeImageResolution(firstNonBlank(apiImage, scraped.imageUrl()));
            String permalink = cleanPermalink(firstNonBlank(root.path("permalink").asText(null), scraped.permalink()));
            boolean isFull = scraped.full()
                    || "fulfillment".equalsIgnoreCase(root.path("shipping").path("logistic_type").asText(""));

            BigDecimal discount = ScrapedProduct.calculateDiscountPercent(apiOriginalPrice, apiPrice);

            log.debug("Scraper ML: enriquecimento via API pública aplicado para {}", scraped.mlItemId());
            return new ScrapedProduct(
                    scraped.mlItemId(),
                    truncate(title, 500),
                    apiPrice,
                    apiOriginalPrice,
                    discount,
                    bestImage,
                    permalink,
                    isFull
            );
        } catch (Exception ex) {
            log.debug("Scraper ML: API pública indisponível/ignorada para {}: {}", scraped.mlItemId(), ex.getMessage());
            return scraped;
        }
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

    private Optional<BigDecimal> extractPdpCurrentPrice(Document doc, JsonNode jsonLd) {
        List<String> selectors = List.of(
                ".ui-pdp-price__second-line .andes-money-amount",
                ".ui-pdp-price__main-container .andes-money-amount:not(.andes-money-amount--previous):not(s)",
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
            if (parsed.isPresent()) {
                return parsed;
            }
        }

        if (jsonLd != null) {
            JsonNode offers = jsonLd.path("offers");
            if (offers.isArray() && !offers.isEmpty()) {
                offers = offers.get(0);
            }
            Optional<BigDecimal> ldPrice = parseJsonDecimal(offers.path("price"));
            if (ldPrice.isPresent()) {
                return ldPrice;
            }
        }
        return Optional.empty();
    }

    private Optional<BigDecimal> extractPdpOriginalPrice(Document doc) {
        List<String> selectors = List.of(
                "s.ui-pdp-price__original-value",
                ".ui-pdp-price__original-value .andes-money-amount",
                ".ui-pdp-price__original-value",
                ".ui-pdp-price__main-container s.andes-money-amount"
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

    private Optional<BigDecimal> parseBrazilianPriceText(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        Matcher matcher = PRICE_NUMBER_PATTERN.matcher(text);
        if (matcher.find()) {
            String intPart = matcher.group(1).replace(".", "");
            String decPart = matcher.group(2);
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
        return Optional.empty();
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
        Elements scripts = doc.select("script[type=application/ld+json]");
        for (Element script : scripts) {
            String json = script.data();
            if (json == null || json.isBlank()) {
                continue;
            }
            try {
                JsonNode node = objectMapper.readTree(json);
                if (node.isArray()) {
                    for (JsonNode item : node) {
                        if ("Product".equalsIgnoreCase(item.path("@type").asText())) {
                            return item;
                        }
                    }
                } else if ("Product".equalsIgnoreCase(node.path("@type").asText())) {
                    return node;
                }
            } catch (Exception ignored) {
                // Ignore malformed third-party JSON-LD blocks
            }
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
