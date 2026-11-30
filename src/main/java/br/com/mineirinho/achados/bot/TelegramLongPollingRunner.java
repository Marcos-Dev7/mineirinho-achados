package br.com.mineirinho.achados.bot;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.dto.TelegramDtos.TelegramUpdate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class TelegramLongPollingRunner implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(TelegramLongPollingRunner.class);

    private final AppProperties properties;
    private final TelegramApiClient telegramApiClient;
    private final TelegramBotHandler botHandler;

    private final AtomicBoolean running = new AtomicBoolean(false);
    private volatile Thread pollingThread;
    private long nextOffset = 0L;

    public TelegramLongPollingRunner(AppProperties properties,
                                     TelegramApiClient telegramApiClient,
                                     TelegramBotHandler botHandler) {
        this.properties = properties;
        this.telegramApiClient = telegramApiClient;
        this.botHandler = botHandler;
    }

    @Override
    public void start() {
        if (!telegramApiClient.isConfigured()) {
            log.warn("Telegram Bot Long Polling NÃO iniciado: configure TELEGRAM_BOT_TOKEN e TELEGRAM_ADMIN_CHAT_ID no .env.");
            return;
        }
        if (running.compareAndSet(false, true)) {
            pollingThread = Thread.ofVirtual()
                    .name("telegram-long-polling")
                    .start(this::pollLoop);
            log.info("Telegram Bot Long Polling iniciado (adminChatId configurado).");
        }
    }

    @Override
    public void stop() {
        if (running.compareAndSet(true, false)) {
            Thread thread = this.pollingThread;
            if (thread != null) {
                thread.interrupt();
            }
            log.info("Telegram Bot Long Polling encerrado.");
        }
    }

    @Override
    public boolean isRunning() {
        return running.get();
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    private void pollLoop() {
        int pollTimeout = Math.max(5, properties.telegram().pollTimeoutSeconds());
        long backoffMs = 2_000L;

        while (running.get() && !Thread.currentThread().isInterrupted()) {
            try {
                List<TelegramUpdate> updates = telegramApiClient.getUpdates(nextOffset, pollTimeout);
                backoffMs = 2_000L;

                for (TelegramUpdate update : updates) {
                    nextOffset = Math.max(nextOffset, update.updateId() + 1L);
                    try {
                        botHandler.handleUpdate(update);
                    } catch (Exception ex) {
                        log.error("Erro ao processar update Telegram {}: {}", update.updateId(), ex.getMessage(), ex);
                    }
                }
            } catch (Exception ex) {
                if (!running.get() || Thread.currentThread().isInterrupted()) {
                    break;
                }
                log.warn("Falha temporária no Long Polling do Telegram (nova tentativa em {}ms): {}",
                        backoffMs, ex.getMessage());
                try {
                    Thread.sleep(backoffMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    break;
                }
                backoffMs = Math.min(backoffMs * 2L, 30_000L);
            }
        }
    }
}
