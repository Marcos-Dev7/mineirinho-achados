package br.com.mineirinho.achados.bot;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.dto.TelegramDtos.FileResponse;
import br.com.mineirinho.achados.dto.TelegramDtos.MessageResponse;
import br.com.mineirinho.achados.dto.TelegramDtos.SendMessageRequest;
import br.com.mineirinho.achados.dto.TelegramDtos.SendPhotoRequest;
import br.com.mineirinho.achados.dto.TelegramDtos.TelegramUpdate;
import br.com.mineirinho.achados.dto.TelegramDtos.UpdatesResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Locale;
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

    public Optional<DownloadedPhoto> downloadPhoto(String fileId) {
        if (!isConfigured() || fileId == null || fileId.isBlank()) {
            return Optional.empty();
        }
        try {
            FileResponse fileResponse = apiRestClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/bot{token}/getFile")
                            .queryParam("file_id", fileId.trim())
                            .build(properties.telegram().botToken()))
                    .retrieve()
                    .body(FileResponse.class);

            if (fileResponse == null || !fileResponse.ok() || fileResponse.result() == null
                    || fileResponse.result().filePath() == null || fileResponse.result().filePath().isBlank()) {
                log.warn("Telegram getFile falhou para fileId={}", fileId);
                return Optional.empty();
            }

            String filePath = fileResponse.result().filePath().trim();
            if (filePath.contains("..")) {
                return Optional.empty();
            }

            byte[] bytes = apiRestClient.get()
                    .uri(uriBuilder -> uriBuilder
                            .path("/file/bot{token}/")
                            .path(filePath)
                            .build(properties.telegram().botToken()))
                    .retrieve()
                    .body(byte[].class);

            if (bytes == null || bytes.length == 0) {
                return Optional.empty();
            }

            String contentType = inferImageContentType(filePath);
            String filename = filePath.contains("/") ? filePath.substring(filePath.lastIndexOf('/') + 1) : filePath;
            return Optional.of(new DownloadedPhoto(bytes, contentType, filename));
        } catch (Exception ex) {
            log.warn("Erro ao baixar foto Telegram (fileId={}): {}", fileId, ex.getMessage());
            return Optional.empty();
        }
    }

    public Optional<Long> sendPhotoBytesWithFallback(String chatId,
                                                     byte[] photoBytes,
                                                     String filename,
                                                     String caption,
                                                     String parseMode) {
        if (!isConfigured() || chatId == null || chatId.isBlank()) {
            log.warn("Telegram não configurado ou chatId ausente; envio de foto ignorado.");
            return Optional.empty();
        }
        if (photoBytes == null || photoBytes.length == 0) {
            return sendMessage(chatId, caption, parseMode, false);
        }
        String safeName = (filename == null || filename.isBlank()) ? "offer.jpg" : filename;
        try {
            MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
            body.add("chat_id", chatId);
            body.add("caption", truncateCaption(caption));
            if (parseMode != null && !parseMode.isBlank()) {
                body.add("parse_mode", parseMode);
            }
            body.add("photo", new ByteArrayResource(photoBytes) {
                @Override
                public String getFilename() {
                    return safeName;
                }
            });

            MessageResponse response = apiRestClient.post()
                    .uri("/bot{token}/sendPhoto", properties.telegram().botToken())
                    .contentType(MediaType.MULTIPART_FORM_DATA)
                    .body(body)
                    .retrieve()
                    .body(MessageResponse.class);

            if (response != null && response.ok() && response.result() != null) {
                return Optional.of(response.result().messageId());
            }
            log.warn("Telegram sendPhoto multipart falhou ({}); usando fallback de texto.",
                    response != null ? response.description() : "resposta vazia");
            return sendMessage(chatId, caption, parseMode, false);
        } catch (Exception ex) {
            log.warn("Erro ao enviar foto multipart Telegram para chat {} ({}); enviando fallback de texto.",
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

    public Optional<Long> sendAdminPhotoBytes(byte[] photoBytes, String filename, String caption, String parseMode) {
        return sendPhotoBytesWithFallback(properties.telegram().adminChatId(), photoBytes, filename, caption, parseMode);
    }

    public Optional<Long> sendPublicChannelPhoto(String photoUrl, String caption, String parseMode) {
        String channelId = properties.telegram().publicChannelId();
        if (channelId == null || channelId.isBlank()) {
            log.warn("TELEGRAM_PUBLIC_CHANNEL_ID não configurado; publicação no canal ignorada.");
            return Optional.empty();
        }
        return sendPhotoWithFallback(channelId, photoUrl, caption, parseMode);
    }

    public Optional<Long> sendPublicChannelPhotoBytes(byte[] photoBytes, String filename, String caption, String parseMode) {
        String channelId = properties.telegram().publicChannelId();
        if (channelId == null || channelId.isBlank()) {
            log.warn("TELEGRAM_PUBLIC_CHANNEL_ID não configurado; publicação no canal ignorada.");
            return Optional.empty();
        }
        return sendPhotoBytesWithFallback(channelId, photoBytes, filename, caption, parseMode);
    }

    private static String inferImageContentType(String filePath) {
        String lower = filePath.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".png")) {
            return "image/png";
        }
        if (lower.endsWith(".webp")) {
            return "image/webp";
        }
        return "image/jpeg";
    }

    public record DownloadedPhoto(byte[] data, String contentType, String filename) {
    }

    private static String truncateCaption(String caption) {
        if (caption == null) {
            return "";
        }
        return caption.length() <= 1024 ? caption : caption.substring(0, 1020) + "...";
    }
}
