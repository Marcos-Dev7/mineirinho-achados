package br.com.mineirinho.achados.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

public final class TelegramDtos {

    private TelegramDtos() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TelegramResponse<T>(
            boolean ok,
            T result,
            @JsonProperty("error_code") Integer errorCode,
            String description
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TelegramUpdate(
            @JsonProperty("update_id") long updateId,
            TelegramMessage message
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TelegramMessage(
            @JsonProperty("message_id") long messageId,
            TelegramChat chat,
            TelegramUser from,
            String text,
            String caption,
            List<TelegramPhotoSize> photo,
            @JsonProperty("reply_to_message") TelegramMessage replyToMessage
    ) {
        public TelegramMessage(long messageId,
                               TelegramChat chat,
                               TelegramUser from,
                               String text,
                               String caption,
                               TelegramMessage replyToMessage) {
            this(messageId, chat, from, text, caption, null, replyToMessage);
        }

        public String effectiveText() {
            if (text != null && !text.isBlank()) {
                return text;
            }
            return caption != null ? caption : "";
        }

        public Optional<String> largestPhotoFileId() {
            if (photo == null || photo.isEmpty()) {
                return Optional.empty();
            }
            return photo.stream()
                    .filter(p -> p.fileId() != null && !p.fileId().isBlank())
                    .max(Comparator.comparingInt((TelegramPhotoSize p) -> p.width() * p.height())
                            .thenComparingLong(p -> p.fileSize() != null ? p.fileSize() : 0L))
                    .map(TelegramPhotoSize::fileId);
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TelegramPhotoSize(
            @JsonProperty("file_id") String fileId,
            @JsonProperty("file_unique_id") String fileUniqueId,
            int width,
            int height,
            @JsonProperty("file_size") Long fileSize
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TelegramFile(
            @JsonProperty("file_id") String fileId,
            @JsonProperty("file_path") String filePath,
            @JsonProperty("file_size") Long fileSize
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record FileResponse(
            boolean ok,
            TelegramFile result,
            @JsonProperty("error_code") Integer errorCode,
            String description
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TelegramChat(
            long id,
            String type,
            String title,
            String username
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record TelegramUser(
            long id,
            String username,
            @JsonProperty("first_name") String firstName
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SendMessageRequest(
            @JsonProperty("chat_id") String chatId,
            String text,
            @JsonProperty("parse_mode") String parseMode,
            @JsonProperty("disable_web_page_preview") Boolean disableWebPagePreview
    ) {
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record SendPhotoRequest(
            @JsonProperty("chat_id") String chatId,
            String photo,
            String caption,
            @JsonProperty("parse_mode") String parseMode
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record UpdatesResponse(
            boolean ok,
            List<TelegramUpdate> result,
            @JsonProperty("error_code") Integer errorCode,
            String description
    ) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record MessageResponse(
            boolean ok,
            TelegramMessage result,
            @JsonProperty("error_code") Integer errorCode,
            String description
    ) {
    }
}
