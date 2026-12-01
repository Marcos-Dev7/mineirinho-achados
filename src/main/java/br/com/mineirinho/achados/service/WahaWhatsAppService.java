package br.com.mineirinho.achados.service;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.domain.Offer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.util.Optional;

@Service
public class WahaWhatsAppService {

    private static final Logger log = LoggerFactory.getLogger(WahaWhatsAppService.class);
    private static final String DEFAULT_SESSION = "default";

    private final AppProperties properties;
    private final RestClient wahaRestClient;

    public WahaWhatsAppService(AppProperties properties,
                               @Qualifier("wahaRestClient") RestClient wahaRestClient) {
        this.properties = properties;
        this.wahaRestClient = wahaRestClient;
    }

    public boolean sendOffer(Offer offer, String formattedMessage) {
        if (!properties.waha().isConfigured()) {
            log.debug("WAHA desabilitado ou não configurado; envio automático para WhatsApp ignorado.");
            return false;
        }
        if (offer == null || formattedMessage == null || formattedMessage.isBlank()) {
            return false;
        }

        try {
            String chatId = properties.waha().groupId().trim();
            Optional<String> publicImageUrl = resolvePublicImageUrl(offer.getImageUrl());

            if (publicImageUrl.isPresent()) {
                if (trySendImage(chatId, publicImageUrl.get(), formattedMessage)) {
                    log.info("WAHA: oferta id={} enviada com imagem para o grupo {}", offer.getId(), chatId);
                    return true;
                }
                log.warn("WAHA: falha ao enviar imagem para oferta id={}; tentando fallback via sendText.", offer.getId());
            }

            if (trySendText(chatId, formattedMessage)) {
                log.info("WAHA: oferta id={} enviada como texto para o grupo {}", offer.getId(), chatId);
                return true;
            }
            return false;
        } catch (Exception ex) {
            log.error("WAHA: erro inesperado ao enviar oferta id={} para WhatsApp: {}", offer.getId(), ex.getMessage(), ex);
            return false;
        }
    }

    Optional<String> resolvePublicImageUrl(String rawImageUrl) {
        if (rawImageUrl == null || rawImageUrl.isBlank()) {
            return Optional.empty();
        }
        String trimmed = rawImageUrl.trim();
        if (trimmed.startsWith("https://") || trimmed.startsWith("http://")) {
            return Optional.of(trimmed);
        }
        if (trimmed.startsWith("/media/")) {
            String baseUrl = properties.normalizedBaseUrl();
            if (baseUrl.startsWith("https://") || baseUrl.startsWith("http://")) {
                return Optional.of(baseUrl + trimmed);
            }
        }
        return Optional.empty();
    }

    private boolean trySendImage(String chatId, String imageUrl, String caption) {
        try {
            SendImageRequest payload = new SendImageRequest(
                    DEFAULT_SESSION,
                    chatId,
                    new FileRef(imageUrl),
                    caption
            );
            postJson("/api/sendImage", payload);
            return true;
        } catch (Exception ex) {
            log.warn("WAHA sendImage falhou (chatId={}, imageUrl={}): {}", chatId, imageUrl, ex.getMessage());
            return false;
        }
    }

    private boolean trySendText(String chatId, String text) {
        try {
            SendTextRequest payload = new SendTextRequest(DEFAULT_SESSION, chatId, text);
            postJson("/api/sendText", payload);
            return true;
        } catch (Exception ex) {
            log.error("WAHA sendText falhou (chatId={}): {}", chatId, ex.getMessage());
            return false;
        }
    }

    private void postJson(String path, Object payload) {
        RestClient.RequestBodySpec spec = wahaRestClient.post()
                .uri(path)
                .contentType(MediaType.APPLICATION_JSON);

        String apiKey = properties.waha().apiKey();
        if (apiKey != null && !apiKey.isBlank()) {
            spec = spec.header("X-Api-Key", apiKey.trim());
        }

        spec.body(payload)
                .retrieve()
                .toBodilessEntity();
    }

    private record SendImageRequest(String session, String chatId, FileRef file, String caption) {
    }

    private record FileRef(String url) {
    }

    private record SendTextRequest(String session, String chatId, String text) {
    }
}
