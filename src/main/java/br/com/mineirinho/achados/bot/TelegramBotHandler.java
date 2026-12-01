package br.com.mineirinho.achados.bot;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.domain.MonitoredTarget;
import br.com.mineirinho.achados.domain.Offer;
import br.com.mineirinho.achados.dto.StatsReport;
import br.com.mineirinho.achados.dto.TelegramDtos.TelegramMessage;
import br.com.mineirinho.achados.dto.TelegramDtos.TelegramUpdate;
import br.com.mineirinho.achados.scraper.MercadoLivreScraperException;
import br.com.mineirinho.achados.service.AnalyticsService;
import br.com.mineirinho.achados.service.CopyFormatterService;
import br.com.mineirinho.achados.service.MonitoredTargetService;
import br.com.mineirinho.achados.service.OfferCurationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;

@Component
public class TelegramBotHandler {

    private static final Logger log = LoggerFactory.getLogger(TelegramBotHandler.class);

    private final AppProperties properties;
    private final TelegramApiClient telegramApiClient;
    private final OfferCurationService curationService;
    private final MonitoredTargetService targetService;
    private final AnalyticsService analyticsService;
    private final CopyFormatterService copyFormatterService;

    public TelegramBotHandler(AppProperties properties,
                              TelegramApiClient telegramApiClient,
                              OfferCurationService curationService,
                              MonitoredTargetService targetService,
                              AnalyticsService analyticsService,
                              CopyFormatterService copyFormatterService) {
        this.properties = properties;
        this.telegramApiClient = telegramApiClient;
        this.curationService = curationService;
        this.targetService = targetService;
        this.analyticsService = analyticsService;
        this.copyFormatterService = copyFormatterService;
    }

    public void handleUpdate(TelegramUpdate update) {
        if (update == null || update.message() == null || update.message().chat() == null) {
            return;
        }

        TelegramMessage message = update.message();
        String incomingChatId = String.valueOf(message.chat().id());
        String adminChatId = properties.telegram().adminChatId();

        // Segurança: aceita comandos e mensagens EXCLUSIVAMENTE do TELEGRAM_ADMIN_CHAT_ID
        if (adminChatId == null || adminChatId.isBlank() || !adminChatId.trim().equals(incomingChatId)) {
            log.debug("Mensagem ignorada de chat não autorizado: {}", incomingChatId);
            return;
        }

        String text = message.effectiveText().trim();
        if (text.isEmpty()) {
            return;
        }

        // 1. Fluxo de aprovação e publicação via Reply
        if (message.replyToMessage() != null && !text.startsWith("/")) {
            handleReplyApproval(message.replyToMessage().messageId(), text);
            return;
        }

        // 2. Comandos administrativos
        if (text.startsWith("/")) {
            handleCommand(text);
            return;
        }

        // 3. Fluxo de publicação direta (link de afiliado) ou garimpo rápido (link normal)
        Optional<String> urlOpt = copyFormatterService.extractFirstUrl(text);
        if (urlOpt.isPresent()) {
            String url = urlOpt.get();
            if (copyFormatterService.isValidAffiliateUrl(url)) {
                handleDirectAffiliateUrl(url);
            } else if (copyFormatterService.isMercadoLivreProductUrl(url)) {
                handleManualProductUrl(url);
            } else {
                telegramApiClient.sendAdminMessage(
                        "ℹ️ Link não reconhecido como anúncio do Mercado Livre. Envie um link oficial de afiliado (meli.la/... ou /sec/...), uma URL de produto (mercadolivre.com.br) ou use /help.",
                        "HTML"
                );
            }
            return;
        }

        telegramApiClient.sendAdminMessage(
                "👋 Envie seu link <code>meli.la/...</code> ou <code>/sec/...</code> para publicação imediata em 1 passo, ou digite /help.",
                "HTML"
        );
    }

    private void handleReplyApproval(long replyToMessageId, String text) {
        Optional<String> urlOpt = copyFormatterService.extractFirstUrl(text);
        if (urlOpt.isEmpty()) {
            telegramApiClient.sendAdminMessage(
                    "⚠️ Nenhuma URL encontrada na resposta. Cole seu link oficial de afiliado (<code>https://mercadolivre.com/sec/...</code> ou <code>https://meli.la/...</code>).",
                    "HTML"
            );
            return;
        }

        OfferCurationService.ApprovalResult result = curationService.approveAndPublishByReply(replyToMessageId, urlOpt.get());
        if (!result.approved()) {
            telegramApiClient.sendAdminMessage("❌ " + CopyFormatterService.escapeHtml(result.errorMessage()), "HTML");
            return;
        }

        sendPublishedConfirmation(result);
    }

    private void handleDirectAffiliateUrl(String affiliateUrl) {
        telegramApiClient.sendAdminMessage("⚡ Extraindo anúncio e publicando oferta...", "HTML");
        try {
            OfferCurationService.DirectPublishResult directResult = curationService.ingestAndPublishAffiliateUrl(affiliateUrl);
            sendPublishedConfirmation(directResult.approval());

            List<Offer> related = directResult.relatedOffers();
            if (related != null && !related.isEmpty()) {
                telegramApiClient.sendAdminMessage(
                        "🎯 <b>Bônus de Garimpo:</b> encontrei <b>" + related.size()
                                + "</b> produto(s) relacionado(s) com desconto real na mesma página. Responda (Reply) com seu link <code>meli.la/...</code> ou <code>/sec/</code> caso queira publicar:",
                        "HTML"
                );
                curationService.notifyPendingOffersForCuration(related);
            }
        } catch (MercadoLivreScraperException ex) {
            log.warn("Falha na publicação direta para {}: {}", affiliateUrl, ex.getMessage());
            telegramApiClient.sendAdminMessage(
                    "❌ Não foi possível extrair os dados desse link: " + CopyFormatterService.escapeHtml(ex.getMessage()),
                    "HTML"
            );
        } catch (Exception ex) {
            log.error("Erro inesperado na publicação direta para {}: {}", affiliateUrl, ex.getMessage(), ex);
            telegramApiClient.sendAdminMessage("❌ Erro inesperado ao publicar o link. Tente novamente.", "HTML");
        }
    }

    private void sendPublishedConfirmation(OfferCurationService.ApprovalResult result) {
        String statusChannel = result.postedToChannel()
                ? "✅ Publicada no canal público do Telegram!"
                : "⚠️ Oferta publicada na Vitrine (canal público não configurado ou indisponível).";

        String confirmation = "✅ <b>Oferta aprovada e publicada!</b>\n"
                + statusChannel + "\n"
                + "🔗 Link rastreável: <code>" + CopyFormatterService.escapeHtml(result.telegramRedirectUrl()) + "</code>\n\n"
                + "📲 <b>Copy pronta para encaminhar no Grupo VIP do WhatsApp abaixo:</b>";

        telegramApiClient.sendAdminMessage(confirmation, "HTML");
        // Envia a Copy WhatsApp limpa (sem parseMode) para manter *negrito* e ~riscado~ nativos do WhatsApp
        telegramApiClient.sendAdminMessage(result.whatsappCopy(), null);
    }

    private void handleManualProductUrl(String url) {
        telegramApiClient.sendAdminMessage("🔎 Coletando dados do anúncio no Mercado Livre...", "HTML");
        try {
            curationService.ingestManualProductUrl(url);
        } catch (MercadoLivreScraperException ex) {
            log.warn("Falha no garimpo manual para {}: {}", url, ex.getMessage());
            telegramApiClient.sendAdminMessage(
                    "❌ Não foi possível extrair os dados desse anúncio: " + CopyFormatterService.escapeHtml(ex.getMessage()),
                    "HTML"
            );
        } catch (Exception ex) {
            log.error("Erro inesperado no garimpo manual para {}: {}", url, ex.getMessage(), ex);
            telegramApiClient.sendAdminMessage("❌ Erro inesperado ao processar a URL. Tente novamente.", "HTML");
        }
    }

    private void handleCommand(String rawText) {
        String[] parts = rawText.split("\\s+", 2);
        String command = parts[0].toLowerCase();
        int atIndex = command.indexOf('@');
        if (atIndex > 0) {
            command = command.substring(0, atIndex);
        }
        String args = parts.length > 1 ? parts[1].trim() : "";

        switch (command) {
            case "/start", "/help" -> sendHelp();
            case "/buscar" -> handleSearchNow(args);
            case "/alvo_add" -> handleAddTarget(args);
            case "/alvo_del" -> handleDeleteTarget(args);
            case "/alvos" -> handleListTargets();
            case "/stats" -> handleStats();
            default -> telegramApiClient.sendAdminMessage(
                    "❓ Comando desconhecido. Use /help para ver todos os comandos disponíveis.",
                    "HTML"
            );
        }
    }

    private void sendHelp() {
        String help = """
                🤖 <b>Mineirinho Achados — Painel de Curadoria</b>

                <b>📌 Publicação em 1 Passo (Modo Imediato):</b>
                1️⃣ Gere seu link de afiliado no app do Mercado Livre (<code>meli.la/...</code> ou <code>/sec/...</code>).
                2️⃣ Cole o link aqui diretamente no chat: o bot extrai o produto, publica no Canal e na Vitrine, devolve a copy do WhatsApp e ainda sugere até 3 relacionados com desconto!
                3️⃣ Para publicar alguma sugestão bônus, responda (Reply) ao card dela com o respectivo link <code>meli.la/...</code> ou <code>/sec/...</code>.

                <b>⚙️ Comandos disponíveis:</b>
                • <code>/buscar &lt;termo&gt;</code> — Busca agora e envia até 3 melhores achados
                • <code>/alvo_add &lt;termo&gt;</code> — Adiciona termo ao Radar automático
                • <code>/alvo_del &lt;id&gt;</code> — Desativa um alvo pelo ID
                • <code>/alvos</code> — Lista os alvos ativos do Radar
                • <code>/stats</code> — Métricas das últimas 24h e 7 dias
                • <code>/help</code> — Exibe esta ajuda
                """;
        telegramApiClient.sendAdminMessage(help, "HTML");
    }

    private void handleSearchNow(String term) {
        if (!properties.scraper().hasOAuthCredentials()) {
            telegramApiClient.sendAdminMessage(
                    "ℹ️ A busca automática por termo está em espera porque <code>ML_CLIENT_ID</code> e <code>ML_CLIENT_SECRET</code> ainda não estão configurados.\n\n"
                            + "⚡ <b>Modo imediato ativo:</b> Cole aqui diretamente um link <code>meli.la/...</code> ou <code>/sec/...</code> gerado no app do Mercado Livre para publicar na hora e receber até 3 sugestões relacionadas!",
                    "HTML"
            );
            return;
        }
        if (term.isBlank()) {
            telegramApiClient.sendAdminMessage("⚠️ Use: <code>/buscar fone bluetooth</code>", "HTML");
            return;
        }
        telegramApiClient.sendAdminMessage(
                "🔎 Buscando ofertas para <b>" + CopyFormatterService.escapeHtml(term) + "</b> no Mercado Livre...",
                "HTML"
        );

        List<Offer> queued = curationService.searchNowAndQueueBest(term, 3);
        if (queued.isEmpty()) {
            telegramApiClient.sendAdminMessage(
                    "ℹ️ Nenhum achado aprovado para <b>" + CopyFormatterService.escapeHtml(term)
                            + "</b> neste momento (filtros de desconto mínimo, FULL, histórico 30d e cooldown aplicados).",
                    "HTML"
            );
        } else {
            telegramApiClient.sendAdminMessage(
                    "✅ Busca finalizada! <b>" + queued.size() + "</b> oferta(s) enviada(s) acima para sua curadoria.",
                    "HTML"
            );
        }
    }

    private void handleAddTarget(String args) {
        if (args.isBlank()) {
            telegramApiClient.sendAdminMessage("⚠️ Use: <code>/alvo_add air fryer</code>", "HTML");
            return;
        }
        try {
            BigDecimal minDiscount = properties.radar().defaultMinDiscount();
            MonitoredTarget saved = targetService.addOrReactivateTarget(args, minDiscount);
            telegramApiClient.sendAdminMessage(
                    "✅ Alvo salvo no Radar!\n"
                            + "🆔 ID: <code>" + saved.getId() + "</code>\n"
                            + "🔎 Termo: <b>" + CopyFormatterService.escapeHtml(saved.getTerm()) + "</b>\n"
                            + "📉 Desconto mínimo: <b>" + saved.getMinDiscount() + "%</b>",
                    "HTML"
            );
        } catch (IllegalArgumentException ex) {
            telegramApiClient.sendAdminMessage("❌ " + CopyFormatterService.escapeHtml(ex.getMessage()), "HTML");
        }
    }

    private void handleDeleteTarget(String args) {
        if (args.isBlank()) {
            telegramApiClient.sendAdminMessage("⚠️ Use: <code>/alvo_del &lt;id&gt;</code> (consulte os IDs em /alvos).", "HTML");
            return;
        }
        try {
            Long id = Long.parseLong(args.trim());
            Optional<MonitoredTarget> removed = targetService.deactivateTarget(id);
            if (removed.isPresent()) {
                telegramApiClient.sendAdminMessage(
                        "🗑️ Alvo desativado: <code>#" + id + "</code> — <b>"
                                + CopyFormatterService.escapeHtml(removed.get().getTerm()) + "</b>",
                        "HTML"
                );
            } else {
                telegramApiClient.sendAdminMessage("❌ Nenhum alvo encontrado com ID <code>" + id + "</code>.", "HTML");
            }
        } catch (NumberFormatException ex) {
            telegramApiClient.sendAdminMessage("⚠️ Informe um ID numérico válido. Ex: <code>/alvo_del 1</code>", "HTML");
        }
    }

    private void handleListTargets() {
        List<MonitoredTarget> targets = targetService.listActiveTargets();
        if (targets.isEmpty()) {
            telegramApiClient.sendAdminMessage("ℹ️ Nenhum alvo ativo no momento. Use <code>/alvo_add &lt;termo&gt;</code>.", "HTML");
            return;
        }
        StringBuilder sb = new StringBuilder("🎯 <b>Alvos Ativos no Radar</b>\n\n");
        for (MonitoredTarget target : targets) {
            sb.append("• <code>#").append(target.getId()).append("</code> — <b>")
                    .append(CopyFormatterService.escapeHtml(target.getTerm()))
                    .append("</b> (mín. ").append(target.getMinDiscount().stripTrailingZeros().toPlainString())
                    .append("% OFF)\n");
        }
        sb.append("\nPara remover: <code>/alvo_del &lt;id&gt;</code>");
        telegramApiClient.sendAdminMessage(sb.toString(), "HTML");
    }

    private void handleStats() {
        StatsReport stats = analyticsService.getStatsReport();
        StringBuilder sb = new StringBuilder("📊 <b>Métricas — Mineirinho Achados</b>\n\n");
        appendPeriodStats(sb, "⏱️ Últimas 24 horas", stats.last24Hours());
        sb.append("\n");
        appendPeriodStats(sb, "📅 Últimos 7 dias", stats.last7Days());
        telegramApiClient.sendAdminMessage(sb.toString(), "HTML");
    }

    private void appendPeriodStats(StringBuilder sb, String title, StatsReport.PeriodStats period) {
        sb.append("<b>").append(title).append("</b>\n");
        sb.append("• Ofertas encontradas: <b>").append(period.offersFound()).append("</b>\n");
        sb.append("• Ofertas publicadas: <b>").append(period.offersPublished()).append("</b>\n");
        sb.append("• Cliques totais: <b>").append(period.totalClicks()).append("</b>\n");
        if (period.clicksBySource().isEmpty()) {
            sb.append("• Cliques por origem: <i>nenhum ainda</i>\n");
        } else {
            sb.append("• Cliques por origem:\n");
            for (Map.Entry<String, Long> entry : period.clicksBySource().entrySet()) {
                sb.append("   └ <code>").append(CopyFormatterService.escapeHtml(entry.getKey()))
                        .append("</code>: <b>").append(entry.getValue()).append("</b>\n");
            }
        }
    }
}
