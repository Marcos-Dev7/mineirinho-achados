package br.com.mineirinho.achados.bot;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.dto.TelegramDtos.MessageResponse;
import br.com.mineirinho.achados.dto.TelegramDtos.SendMessageRequest;
import br.com.mineirinho.achados.dto.TelegramDtos.SendPhotoRequest;
import br.com.mineirinho.achados.dto.TelegramDtos.TelegramUpdate;
import br.com.mineirinho.achados.dto.TelegramDtos.UpdatesResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Optional;

@Component
public class TelegramApiClient {

    private static final Logger log = LoggerFactory.getLogger(TelegramApiClient.class);

    private final AppProperties properties;
    private final RestClient apiRestClient;
    private final RestClient pollingRestClient;

    public TelegramApiClient(AppProperties properties,
                             @Qualifier("telegramApiRestClient") RestClient apiRestClient,
                             @Qualifier("telegramPollingRestClient") RestClient pollingRestClient) {
        this.properties = properties;
        this.apiRestClient = apiRestClient;
        this.pollingRestClient = pollingRestClient;
    }

    public boolean isConfigured() {
        return properties.telegram().isConfigured();
    }

    public List<TelegramUpdate> getUpdates(long offset, int timeoutSeconds) {
        if (!isConfigured()) {
            return List.of();
        }
        UpdatesResponse response = pollingRestClient.get()
                .uri(uriBuilder -> uriBuilder
                        .path("/bot{token}/getUpdates")
                        .queryParam("offset", offset)
                        .queryParam("timeout", timeoutSeconds)
                        .queryParam("allowed_updates", "[\"message\"]")
                        .build(properties.telegram().botToken()))
                .retrieve()
                .body(UpdatesResponse.class);

        if (response == null || !response.ok() || response.result() == null) {
            if (response != null && !response.ok()) {
                log.warn("Telegram getUpdates retornou erro {}: {}", response.errorCode(), response.description());
            }
            return List.of();
        }
        return response.result();
    }

    public Optional<Long> sendMessage(String chatId, String text, String parseMode, boolean disablePreview) {
        if (!isConfigured() || chatId == null || chatId.isBlank()) {
            log.warn("Telegram não configurado ou chatId ausente; envio de mensagem ignorado.");
            return Optional.empty();
        }
        try {
            SendMessageRequest payload = new SendMessageRequest(chatId, text, parseMode, disablePreview);
            MessageResponse response = apiRestClient.post()
                    .uri("/bot{token}/sendMessage", properties.telegram().botToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(MessageResponse.class);

            if (response != null && response.ok() && response.result() != null) {
                return Optional.of(response.result().messageId());
            }
            log.warn("Telegram sendMessage falhou para chat {}: {}",
                    chatId, response != null ? response.description() : "resposta vazia");
            return Optional.empty();
        } catch (Exception ex) {
            log.error("Erro ao enviar mensagem Telegram para chat {}: {}", chatId, ex.getMessage());
            return Optional.empty();
        }
    }

    public Optional<Long> sendPhotoWithFallback(String chatId, String photoUrl, String caption, String parseMode) {
        if (!isConfigured() || chatId == null || chatId.isBlank()) {
            log.warn("Telegram não configurado ou chatId ausente; envio de foto ignorado.");
            return Optional.empty();
        }
        if (photoUrl == null || photoUrl.isBlank()) {
            return sendMessage(chatId, caption, parseMode, false);
        }
        try {
            SendPhotoRequest payload = new SendPhotoRequest(chatId, photoUrl, truncateCaption(caption), parseMode);
            MessageResponse response = apiRestClient.post()
                    .uri("/bot{token}/sendPhoto", properties.telegram().botToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(payload)
                    .retrieve()
                    .body(MessageResponse.class);

            if (response != null && response.ok() && response.result() != null) {
                return Optional.of(response.result().messageId());
            }
            log.warn("Telegram sendPhoto falhou ({}); usando fallback de texto.",
                    response != null ? response.description() : "resposta vazia");
            return sendMessage(chatId, caption, parseMode, false);
        } catch (Exception ex) {
            log.warn("Erro ao enviar foto Telegram para chat {} ({}); enviando fallback de texto.",
                    chatId, ex.getMessage());
            return sendMessage(chatId, caption, parseMode, false);
        }
    }

    public Optional<Long> sendAdminMessage(String text, String parseMode) {
        return sendMessage(properties.telegram().adminChatId(), text, parseMode, true);
    }

    public Optional<Long> sendAdminPhoto(String photoUrl, String caption, String parseMode) {
        return sendPhotoWithFallback(properties.telegram().adminChatId(), photoUrl, caption, parseMode);
    }

    public Optional<Long> sendPublicChannelPhoto(String photoUrl, String caption, String parseMode) {
        String channelId = properties.telegram().publicChannelId();
        if (channelId == null || channelId.isBlank()) {
            log.warn("TELEGRAM_PUBLIC_CHANNEL_ID não configurado; publicação no canal ignorada.");
            return Optional.empty();
        }
        return sendPhotoWithFallback(channelId, photoUrl, caption, parseMode);
    }

    private static String truncateCaption(String caption) {
        if (caption == null) {
            return "";
        }
        return caption.length() <= 1024 ? caption : caption.substring(0, 1020) + "...";
    }
}
