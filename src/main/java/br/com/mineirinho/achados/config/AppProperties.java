package br.com.mineirinho.achados.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.math.BigDecimal;

@ConfigurationProperties(prefix = "app")
public record AppProperties(
        @DefaultValue("http://localhost:8080") String baseUrl,
        @DefaultValue("Mineirinho Achados | Ofertas") String siteName,
        @DefaultValue("") String whatsappGroupUrl,
        @DefaultValue("") String telegramChannelUrl,
        @DefaultValue("mineirinho-achados-lgpd-salt") String analyticsHashSalt,
        @DefaultValue RadarProperties radar,
        @DefaultValue ScraperProperties scraper,
        @DefaultValue TelegramProperties telegram,
        @DefaultValue WahaProperties waha
) {

    public String normalizedBaseUrl() {
        if (baseUrl == null || baseUrl.isBlank()) {
            return "http://localhost:8080";
        }
        String trimmed = baseUrl.trim();
        return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
    }

    public record RadarProperties(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("0 */30 * * * *") String cron,
            @DefaultValue("false") boolean onlyFullOffers,
            @DefaultValue("10.0") BigDecimal defaultMinDiscount,
            @DefaultValue("7") int offerCooldownDays,
            @DefaultValue("30") int priceHistoryDays,
            @DefaultValue("2500") long minDelayMs,
            @DefaultValue("4500") long maxDelayMs,
            @DefaultValue("true") boolean includeDailyDeals,
            @DefaultValue("3") int maxOffersPerTarget
    ) {
    }

    public record ScraperProperties(
            @DefaultValue("10000") int timeoutMs,
            @DefaultValue("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            String userAgent,
            @DefaultValue("https://api.mercadolibre.com") String mlApiBaseUrl,
            @DefaultValue("") String mlClientId,
            @DefaultValue("") String mlClientSecret
    ) {
        public boolean hasOAuthCredentials() {
            return mlClientId != null && !mlClientId.isBlank()
                    && mlClientSecret != null && !mlClientSecret.isBlank();
        }
    }

    public record TelegramProperties(
            @DefaultValue("true") boolean enabled,
            @DefaultValue("https://api.telegram.org") String apiBaseUrl,
            @DefaultValue("") String botToken,
            @DefaultValue("") String adminChatId,
            @DefaultValue("") String publicChannelId,
            @DefaultValue("25") int pollTimeoutSeconds
    ) {
        public boolean isConfigured() {
            return enabled
                    && botToken != null
                    && !botToken.isBlank()
                    && !botToken.contains("SEU_TOKEN")
                    && adminChatId != null
                    && !adminChatId.isBlank();
        }
    }

    public record WahaProperties(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("http://waha:3000") String baseUrl,
            @DefaultValue("") String apiKey,
            @DefaultValue("") String groupId
    ) {
        public boolean isConfigured() {
            return enabled
                    && baseUrl != null && !baseUrl.isBlank()
                    && groupId != null && !groupId.isBlank();
        }

        public String normalizedBaseUrl() {
            if (baseUrl == null || baseUrl.isBlank()) {
                return "http://waha:3000";
            }
            String trimmed = baseUrl.trim();
            return trimmed.endsWith("/") ? trimmed.substring(0, trimmed.length() - 1) : trimmed;
        }
    }
}
