package br.com.mineirinho.achados.service;

import br.com.mineirinho.achados.domain.Offer;
import br.com.mineirinho.achados.repository.OfferRepository;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.text.Normalizer;
import java.text.NumberFormat;
import java.util.Locale;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

@Service
public class CopyFormatterService {

    private static final int MAX_CLEAN_TITLE_LENGTH = 65;
    private static final int MAX_SLUG_PREFIX_LENGTH = 48;
    private static final String SLUG_ALPHABET = "abcdefghijklmnopqrstuvwxyz0123456789";
    private static final Locale PT_BR = Locale.of("pt", "BR");

    private static final Pattern URL_EXTRACTOR = Pattern.compile("(https?://[^\\s<>\"'\\)]+)", Pattern.CASE_INSENSITIVE);
    private static final Pattern OFFICIAL_AFFILIATE_PATTERN = Pattern.compile(
            "^https?://(?:www\\.)?(?:mercadolivre\\.com(?:\\.br)?/sec/[A-Za-z0-9_-]+(?:[/?#].*)?|meli\\.la/[A-Za-z0-9_-]+(?:[/?#].*)?)$",
            Pattern.CASE_INSENSITIVE
    );
    private static final Pattern ML_PRODUCT_URL_PATTERN = Pattern.compile(
            "^https?://(?:[a-z0-9-]+\\.)?(?:mercadolivre\\.com\\.br/.+|meli\\.la/[A-Za-z0-9_-]+.*)$",
            Pattern.CASE_INSENSITIVE
    );

    private static final Pattern SEO_NOISE_PATTERN = Pattern.compile(
            "(?i)\\b(?:envio\\s+imediato|pronta\\s+entrega|frete\\s+gr[aá]tis|nota\\s+fiscal|com\\s+nf|nf-e|100%\\s+original|original\\s+lacrado|lacrado|promo[cç][aã]o|oferta\\s+rel[aâ]mpago|super\\s+oferta|queima\\s+de\\s+estoque|brinde|garantia\\s+de\\s+f[aá]brica|novo\\s+modelo)\\b"
    );

    private final OfferRepository offerRepository;
    private final SecureRandom secureRandom = new SecureRandom();

    public CopyFormatterService(OfferRepository offerRepository) {
        this.offerRepository = offerRepository;
    }

    public String cleanTitle(String titleRaw) {
        if (titleRaw == null || titleRaw.isBlank()) {
            return "Oferta Especial Mercado Livre";
        }
        String cleaned = SEO_NOISE_PATTERN.matcher(titleRaw).replaceAll(" ");
        cleaned = cleaned
                .replaceAll("[\\[\\]\\(\\)\\|•★🔥⚡]+", " ")
                .replaceAll("\\s*[-–—/]+\\s*$", "")
                .replaceAll("\\s{2,}", " ")
                .trim();

        if (cleaned.isBlank()) {
            cleaned = titleRaw.trim().replaceAll("\\s{2,}", " ");
        }

        if (cleaned.length() <= MAX_CLEAN_TITLE_LENGTH) {
            return cleaned;
        }

        int cutIndex = cleaned.lastIndexOf(' ', MAX_CLEAN_TITLE_LENGTH - 1);
        if (cutIndex < 25) {
            cutIndex = MAX_CLEAN_TITLE_LENGTH;
        }
        return cleaned.substring(0, cutIndex).replaceAll("[,;:\\-–/\\s]+$", "").trim();
    }

    public String generateUniqueSlug(String titleClean) {
        String base = Normalizer.normalize(titleClean != null ? titleClean : "oferta", Normalizer.Form.NFD)
                .replaceAll("\\p{InCombiningDiacriticalMarks}+", "")
                .toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9]+", "-")
                .replaceAll("^-+|-+$", "");

        if (base.isBlank()) {
            base = "oferta-ml";
        }
        if (base.length() > MAX_SLUG_PREFIX_LENGTH) {
            int dashIdx = base.lastIndexOf('-', MAX_SLUG_PREFIX_LENGTH);
            base = dashIdx >= 15 ? base.substring(0, dashIdx) : base.substring(0, MAX_SLUG_PREFIX_LENGTH);
            base = base.replaceAll("-+$", "");
        }

        for (int attempt = 0; attempt < 10; attempt++) {
            String candidate = base + "-" + randomSuffix(4);
            if (!offerRepository.existsBySlug(candidate)) {
                return candidate;
            }
        }
        return base + "-" + randomSuffix(8);
    }

    public Optional<String> extractFirstUrl(String text) {
        if (text == null || text.isBlank()) {
            return Optional.empty();
        }
        Matcher matcher = URL_EXTRACTOR.matcher(text);
        if (matcher.find()) {
            String url = matcher.group(1).replaceAll("[.,;:!?]+$", "");
            return Optional.of(url);
        }
        return Optional.empty();
    }

    public boolean isValidAffiliateUrl(String url) {
        return url != null && OFFICIAL_AFFILIATE_PATTERN.matcher(url.trim()).matches();
    }

    public boolean isMercadoLivreProductUrl(String url) {
        if (url == null || url.isBlank()) {
            return false;
        }
        String trimmed = url.trim();
        if (trimmed.toLowerCase(Locale.ROOT).contains("/sec/")) {
            return false;
        }
        return ML_PRODUCT_URL_PATTERN.matcher(trimmed).matches();
    }

    public String buildCurationCaption(Offer offer, boolean manualPick) {
        StringBuilder sb = new StringBuilder();
        sb.append(manualPick ? "🎯 <b>GARIMPO MANUAL PARA CURADORIA</b>\n\n" : "🔎 <b>NOVO ACHADO DO RADAR</b>\n\n");
        sb.append("📦 <b>").append(escapeHtml(offer.getTitleRaw())).append("</b>\n");
        sb.append("🆔 <code>").append(escapeHtml(offer.getMlItemId())).append("</code>");
        if (offer.isFull()) {
            sb.append("  |  ⚡ <b>FULL</b>");
        }
        sb.append("\n\n");

        if (hasDiscount(offer)) {
            sb.append("🏷️ De: <s>").append(formatBrl(offer.getOriginalPrice())).append("</s>\n");
            sb.append("💰 Por: <b>").append(formatBrl(offer.getPrice())).append("</b>");
            sb.append(" (<b>").append(formatDiscountInt(offer.getDiscountPercent())).append("% OFF</b>)\n");
        } else {
            sb.append("💰 Preço: <b>").append(formatBrl(offer.getPrice())).append("</b>\n");
        }

        sb.append("\n🔗 <a href=\"").append(escapeHtml(offer.getPermalink())).append("\">Abrir anúncio no Mercado Livre</a>\n\n");
        sb.append("👉 <i>Responda (Reply) esta mensagem colando seu link oficial de afiliado (/sec/ ou meli.la) para publicar.</i>");
        return sb.toString();
    }

    public String buildTelegramChannelCopy(Offer offer, String redirectUrl) {
        String title = offer.getTitleClean() != null && !offer.getTitleClean().isBlank()
                ? offer.getTitleClean()
                : cleanTitle(offer.getTitleRaw());

        StringBuilder sb = new StringBuilder();
        if (hasDiscount(offer)) {
            sb.append("🔥 <b>ACHADÃO COM ").append(formatDiscountInt(offer.getDiscountPercent())).append("% OFF!</b>");
        } else {
            sb.append("🔥 <b>ACHADO IMPERDÍVEL NO MERCADO LIVRE!</b>");
        }
        if (offer.isFull()) {
            sb.append(" ⚡ <b>FULL</b>");
        }
        sb.append("\n\n");
        sb.append("🛍️ <b>").append(escapeHtml(title)).append("</b>\n\n");

        if (hasDiscount(offer)) {
            sb.append("❌ De: <s>").append(formatBrl(offer.getOriginalPrice())).append("</s>\n");
            sb.append("✅ Por apenas: <b>").append(formatBrl(offer.getPrice())).append("</b>\n");
        } else {
            sb.append("✅ Por apenas: <b>").append(formatBrl(offer.getPrice())).append("</b>\n");
        }

        sb.append("\n👇 <b>Garanta o seu antes que acabe:</b>\n");
        sb.append("🔗 <a href=\"").append(escapeHtml(redirectUrl)).append("\">").append(escapeHtml(redirectUrl)).append("</a>\n\n");
        sb.append("⚠️ <i>Preço e disponibilidade sujeitos a alteração pelo Mercado Livre.</i>");
        return sb.toString();
    }

    public String buildWhatsAppCopy(Offer offer, String redirectUrl) {
        String title = offer.getTitleClean() != null && !offer.getTitleClean().isBlank()
                ? offer.getTitleClean()
                : cleanTitle(offer.getTitleRaw());

        StringBuilder sb = new StringBuilder();
        if (hasDiscount(offer)) {
            sb.append("🔥 *ACHADÃO COM ").append(formatDiscountInt(offer.getDiscountPercent())).append("% OFF!*");
        } else {
            sb.append("🔥 *ACHADO IMPERDÍVEL NO MERCADO LIVRE!*");
        }
        if (offer.isFull()) {
            sb.append(" ⚡ *Envio FULL*");
        }
        sb.append("\n\n");
        sb.append("🛍️ *").append(title).append("*\n\n");

        if (hasDiscount(offer)) {
            sb.append("❌ De: ~").append(formatBrl(offer.getOriginalPrice())).append("~\n");
            sb.append("✅ Por apenas: *").append(formatBrl(offer.getPrice())).append("*\n");
        } else {
            sb.append("✅ Por apenas: *").append(formatBrl(offer.getPrice())).append("*\n");
        }

        sb.append("\n👇 *Pegue a oferta agora:*\n");
        sb.append(redirectUrl).append("\n\n");
        sb.append("⚠️ _Corra! O preço pode mudar a qualquer momento._");
        return sb.toString();
    }

    public String formatBrl(BigDecimal amount) {
        if (amount == null) {
            return "R$ 0,00";
        }
        NumberFormat nf = NumberFormat.getCurrencyInstance(PT_BR);
        return nf.format(amount).replace('\u00A0', ' ');
    }

    public int formatDiscountInt(BigDecimal discountPercent) {
        if (discountPercent == null) {
            return 0;
        }
        return discountPercent.setScale(0, RoundingMode.HALF_UP).intValue();
    }

    public boolean hasDiscount(Offer offer) {
        return offer.getOriginalPrice() != null
                && offer.getPrice() != null
                && offer.getOriginalPrice().compareTo(offer.getPrice()) > 0
                && offer.getDiscountPercent() != null
                && offer.getDiscountPercent().compareTo(BigDecimal.ZERO) > 0;
    }

    public static String escapeHtml(String text) {
        if (text == null) {
            return "";
        }
        return text.replace("&", "&amp;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\"", "&quot;");
    }

    private String randomSuffix(int length) {
        StringBuilder sb = new StringBuilder(length);
        for (int i = 0; i < length; i++) {
            sb.append(SLUG_ALPHABET.charAt(secureRandom.nextInt(SLUG_ALPHABET.length())));
        }
        return sb.toString();
    }
}
