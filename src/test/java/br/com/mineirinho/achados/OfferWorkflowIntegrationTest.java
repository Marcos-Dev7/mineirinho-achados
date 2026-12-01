package br.com.mineirinho.achados;

import br.com.mineirinho.achados.bot.TelegramApiClient;
import br.com.mineirinho.achados.bot.TelegramBotHandler;
import br.com.mineirinho.achados.domain.MonitoredTarget;
import br.com.mineirinho.achados.domain.Offer;
import br.com.mineirinho.achados.domain.OfferStatus;
import br.com.mineirinho.achados.dto.ScrapedProduct;
import br.com.mineirinho.achados.dto.TelegramDtos.TelegramChat;
import br.com.mineirinho.achados.dto.TelegramDtos.TelegramMessage;
import br.com.mineirinho.achados.dto.TelegramDtos.TelegramPhotoSize;
import br.com.mineirinho.achados.dto.TelegramDtos.TelegramUpdate;
import br.com.mineirinho.achados.repository.ClickEventRepository;
import br.com.mineirinho.achados.repository.OfferRepository;
import br.com.mineirinho.achados.scraper.MercadoLivreBlockedException;
import br.com.mineirinho.achados.scraper.MercadoLivreScraperService;
import br.com.mineirinho.achados.service.MonitoredTargetService;
import br.com.mineirinho.achados.service.OfferCurationService;
import br.com.mineirinho.achados.service.OfferRadarScheduler;
import br.com.mineirinho.achados.service.PriceHistoryService;
import br.com.mineirinho.achados.service.WahaWhatsAppService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OfferWorkflowIntegrationTest {

    @Autowired
    private MonitoredTargetService targetService;

    @Autowired
    private PriceHistoryService priceHistoryService;

    @Autowired
    private OfferCurationService curationService;

    @Autowired
    private OfferRepository offerRepository;

    @Autowired
    private ClickEventRepository clickEventRepository;

    @Autowired
    private TelegramBotHandler telegramBotHandler;

    @Autowired
    private OfferRadarScheduler radarScheduler;

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private TelegramApiClient telegramApiClient;

    @MockitoBean
    private MercadoLivreScraperService scraperService;

    @MockitoBean
    private WahaWhatsAppService wahaWhatsAppService;

    @Test
    void shouldLoadSeededMonitoredTargetsFromFlyway() {
        List<MonitoredTarget> targets = targetService.listActiveTargets();
        assertThat(targets)
                .extracting(MonitoredTarget::getTerm)
                .contains("fone bluetooth", "smartwatch", "air fryer");
    }

    @Test
    void shouldEnforceAntiHalfOfDoubleAndCooldownAndPublishToVitrineAndRedirect() throws Exception {
        when(telegramApiClient.sendAdminPhoto(any(), anyString(), any())).thenReturn(Optional.of(777001L));
        when(telegramApiClient.sendPublicChannelPhoto(any(), anyString(), any())).thenReturn(Optional.of(888001L));

        // 1. Registra histórico anterior mais barato (R$ 100,00) -> produto a R$ 110,00 deve ser barrado
        priceHistoryService.recordPrice("MLB555000111", new BigDecimal("100.00"), new BigDecimal("150.00"));
        ScrapedProduct inflated = new ScrapedProduct(
                "MLB555000111",
                "Smartwatch Falso Desconto",
                new BigDecimal("110.00"),
                new BigDecimal("220.00"),
                new BigDecimal("50.00"),
                "https://http2.mlstatic.com/img-O.jpg",
                "https://produto.mercadolivre.com.br/MLB-555000111",
                true
        );
        assertThat(curationService.evaluateAndQueueRadarProduct(inflated, new BigDecimal("20.0"), true)).isEmpty();

        // 2. Produto novo legítimo com desconto real e FULL -> aprovado para curadoria
        ScrapedProduct legit = new ScrapedProduct(
                "MLB999000222",
                "Air Fryer Mondial 4L Preta 1500W Envio Imediato",
                new BigDecimal("249.90"),
                new BigDecimal("399.90"),
                new BigDecimal("37.51"),
                "https://http2.mlstatic.com/airfryer-O.jpg",
                "https://produto.mercadolivre.com.br/MLB-999000222",
                true
        );
        Optional<Offer> queuedOpt = curationService.evaluateAndQueueRadarProduct(legit, new BigDecimal("20.0"), true);
        assertThat(queuedOpt).isPresent();
        Offer queued = offerRepository.findById(queuedOpt.get().getId()).orElseThrow();
        assertThat(queued.getStatus()).isEqualTo(OfferStatus.PENDING_CURATION);
        assertThat(queued.getTelegramAdminMessageId()).isEqualTo(777001L);

        // 3. Mesmo item novamente dentro do cooldown -> deve ser bloqueado
        assertThat(curationService.evaluateAndQueueRadarProduct(legit, new BigDecimal("20.0"), true)).isEmpty();

        // 4. Admin aprova via Reply com link oficial /sec/
        OfferCurationService.ApprovalResult approval = curationService.approveAndPublishByReply(
                777001L,
                "https://mercadolivre.com/sec/abcXYZ123"
        );
        assertThat(approval.approved()).isTrue();
        assertThat(approval.postedToChannel()).isTrue();
        assertThat(approval.offer().getStatus()).isEqualTo(OfferStatus.PUBLISHED);
        String slug = approval.offer().getSlug();
        assertThat(slug).isNotBlank();
        assertThat(approval.whatsappCopy()).contains("/ir/" + slug + "?src=wpp");

        // 5. Redirector HTTP 302 funciona e dispara persistência assíncrona do clique
        long clicksBefore = clickEventRepository.count();
        mockMvc.perform(get("/ir/{slug}", slug)
                        .param("src", "tg")
                        .header("User-Agent", "JUnit-Test-Agent")
                        .header("X-Forwarded-For", "203.0.113.10"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://mercadolivre.com/sec/abcXYZ123"));

        // Aguarda brevemente o @Async gravar o clique
        long deadline = System.currentTimeMillis() + 3000;
        while (clickEventRepository.count() <= clicksBefore && System.currentTimeMillis() < deadline) {
            Thread.sleep(50);
        }
        assertThat(clickEventRepository.count()).isGreaterThan(clicksBefore);

        // 6. Slug inexistente redireciona para base URL /
        mockMvc.perform(get("/ir/slug-inexistente"))
                .andExpect(status().isFound())
                .andExpect(header().string("Location", "https://achados.teste.local/"));

        // 7. Vitrine Web exibe oferta publicada, economia calculada, filtros, tema e botões sociais
        mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Air Fryer Mondial 4L")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/ir/" + slug + "?src=vitrine")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Grupo VIP WhatsApp")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Economize")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("R$ 150,00")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("filter-chips")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/js/vitrine.js")));

        mockMvc.perform(get("/css/vitrine.css")).andExpect(status().isOk());
        mockMvc.perform(get("/js/vitrine.js")).andExpect(status().isOk());
    }

    @Test
    void shouldIgnoreUnauthorizedTelegramChats() {
        TelegramUpdate unauthorized = new TelegramUpdate(
                1001L,
                new TelegramMessage(10L, new TelegramChat(12345L, "private", null, "hacker"), null, "/stats", null, null)
        );

        telegramBotHandler.handleUpdate(unauthorized);

        verify(telegramApiClient, never()).sendAdminMessage(anyString(), any());
        verify(telegramApiClient, never()).sendMessage(anyString(), anyString(), any(), any(Boolean.class));
    }

    @Test
    void shouldPublishAffiliateLinkInOneStepAndQueueBonusRelatedOffersAndHandleSearchWithoutOAuth() {
        ScrapedProduct main = new ScrapedProduct(
                "MLB7881306420",
                "Moldura 50x70 com Acetato Clic Store",
                new BigDecimal("62.99"),
                new BigDecimal("68.80"),
                new BigDecimal("8.44"),
                "https://http2.mlstatic.com/D_NQ_NP_711911-MLA-O.jpg",
                "https://www.mercadolivre.com.br/moldura-50x70/p/MLB80919816",
                false
        );
        ScrapedProduct bonus1 = new ScrapedProduct(
                "MLB3301481522",
                "Quadro Moldura 50x70 Caixa Alta Com Vidro",
                new BigDecimal("95.99"),
                new BigDecimal("162.50"),
                new BigDecimal("40.93"),
                "https://http2.mlstatic.com/D_NQ_NP_330148-MLA-O.jpg",
                "https://produto.mercadolivre.com.br/MLB-3301481522",
                false
        );

        when(scraperService.scrapeProductWithRelated("https://meli.la/2n22xuZ", 3))
                .thenReturn(new MercadoLivreScraperService.SocialPageResult(main, List.of(bonus1)));
        when(telegramApiClient.sendPublicChannelPhoto(anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(991001L));
        when(telegramApiClient.sendAdminPhoto(anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(992001L));

        TelegramUpdate affiliatePaste = new TelegramUpdate(
                2001L,
                new TelegramMessage(20L, new TelegramChat(999999L, "private", null, "admin"), null, "https://meli.la/2n22xuZ", null, null)
        );
        telegramBotHandler.handleUpdate(affiliatePaste);

        Offer published = offerRepository.findAll().stream()
                .filter(o -> "MLB7881306420".equals(o.getMlItemId()))
                .findFirst()
                .orElseThrow();
        assertThat(published.getStatus()).isEqualTo(OfferStatus.PUBLISHED);
        assertThat(published.getAffiliateUrl()).isEqualTo("https://meli.la/2n22xuZ");
        assertThat(published.getSlug()).isNotBlank();

        Offer bonusPending = offerRepository.findAll().stream()
                .filter(o -> "MLB3301481522".equals(o.getMlItemId()))
                .findFirst()
                .orElseThrow();
        assertThat(bonusPending.getStatus()).isEqualTo(OfferStatus.PENDING_CURATION);
        assertThat(bonusPending.getTelegramAdminMessageId()).isEqualTo(992001L);

        verify(telegramApiClient).sendPublicChannelPhoto(
                org.mockito.ArgumentMatchers.eq("https://http2.mlstatic.com/D_NQ_NP_711911-MLA-O.jpg"),
                org.mockito.ArgumentMatchers.contains("/ir/" + published.getSlug() + "?src=tg"),
                org.mockito.ArgumentMatchers.eq("HTML")
        );
        verify(wahaWhatsAppService).sendOffer(
                org.mockito.ArgumentMatchers.argThat(o -> published.getId().equals(o.getId())),
                org.mockito.ArgumentMatchers.contains("/ir/" + published.getSlug() + "?src=wpp")
        );
        verify(telegramApiClient).sendAdminMessage(
                org.mockito.ArgumentMatchers.contains("/ir/" + published.getSlug() + "?src=wpp"),
                org.mockito.ArgumentMatchers.isNull()
        );

        // Sem OAuth configurado, /buscar e Radar orientam o uso de meli.la/... sem falhar
        TelegramUpdate searchCmd = new TelegramUpdate(
                2002L,
                new TelegramMessage(21L, new TelegramChat(999999L, "private", null, "admin"), null, "/buscar fone bluetooth", null, null)
        );
        telegramBotHandler.handleUpdate(searchCmd);
        radarScheduler.executeRadarCycle();

        verify(telegramApiClient).sendAdminMessage(
                org.mockito.ArgumentMatchers.contains("ML_CLIENT_ID"),
                org.mockito.ArgumentMatchers.eq("HTML")
        );
    }

    @Test
    void shouldFallbackToTelegramPhotoAndCaptionWhenMercadoLivreBlocksHtml() throws Exception {
        byte[] fakeJpg = new byte[]{1, 2, 3, 4, 5, 6};

        // Cenário A: bloqueio ML + foto + título + preço na legenda -> publica imediatamente
        // (mesmo se o WAHA lançar erro de rede, Telegram e Vitrine não podem ser interrompidos)
        when(wahaWhatsAppService.sendOffer(any(), anyString())).thenThrow(new RuntimeException("WAHA timeout"));
        when(scraperService.scrapeProductWithRelated("https://meli.la/blockedA", 3))
                .thenThrow(new MercadoLivreBlockedException("Anti-bot block"));
        when(telegramApiClient.downloadPhoto("file_large_A"))
                .thenReturn(Optional.of(new TelegramApiClient.DownloadedPhoto(fakeJpg, "image/jpeg", "photoA.jpg")));
        when(telegramApiClient.sendPublicChannelPhotoBytes(any(byte[].class), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(994001L));

        List<TelegramPhotoSize> photosA = List.of(
                new TelegramPhotoSize("file_small_A", "u1", 90, 90, 500L),
                new TelegramPhotoSize("file_large_A", "u2", 800, 800, 15000L)
        );
        TelegramUpdate updateA = new TelegramUpdate(
                3001L,
                new TelegramMessage(30L, new TelegramChat(999999L, "private", null, "admin"), null,
                        null, "Fone JBL Tune 520BT De R$ 299,90 por R$ 189,90 https://meli.la/blockedA", photosA, null)
        );
        telegramBotHandler.handleUpdate(updateA);

        Offer publishedA = offerRepository.findAll().stream()
                .filter(o -> "https://meli.la/blockedA".equals(o.getAffiliateUrl()))
                .findFirst()
                .orElseThrow();
        assertThat(publishedA.getStatus()).isEqualTo(OfferStatus.PUBLISHED);
        assertThat(publishedA.getPrice()).isEqualByComparingTo("189.90");
        assertThat(publishedA.getOriginalPrice()).isEqualByComparingTo("299.90");
        assertThat(publishedA.getImageUrl()).startsWith("/media/");

        mockMvc.perform(get(publishedA.getImageUrl()))
                .andExpect(status().isOk())
                .andExpect(content().bytes(fakeJpg));

        verify(telegramApiClient).sendPublicChannelPhotoBytes(
                org.mockito.ArgumentMatchers.eq(fakeJpg),
                anyString(),
                org.mockito.ArgumentMatchers.contains("/ir/" + publishedA.getSlug() + "?src=tg"),
                org.mockito.ArgumentMatchers.eq("HTML")
        );

        // Cenário B: bloqueio ML + foto + título sem preço -> salva rascunho e publica após Reply com valor
        when(scraperService.scrapeProductWithRelated("https://meli.la/blockedB", 3))
                .thenThrow(new MercadoLivreBlockedException("Anti-bot block"));
        when(telegramApiClient.downloadPhoto("file_large_B"))
                .thenReturn(Optional.of(new TelegramApiClient.DownloadedPhoto(fakeJpg, "image/jpeg", "photoB.jpg")));
        when(telegramApiClient.sendAdminPhotoBytes(any(byte[].class), anyString(), anyString(), anyString()))
                .thenReturn(Optional.of(995001L));

        List<TelegramPhotoSize> photosB = List.of(
                new TelegramPhotoSize("file_large_B", "u3", 800, 800, 12000L)
        );
        TelegramUpdate updateB = new TelegramUpdate(
                3002L,
                new TelegramMessage(31L, new TelegramChat(999999L, "private", null, "admin"), null,
                        null, "Air Fryer Mondial 4L Preta https://meli.la/blockedB", photosB, null)
        );
        telegramBotHandler.handleUpdate(updateB);

        Offer draftB = offerRepository.findByTelegramAdminMessageId(995001L).orElseThrow();
        assertThat(draftB.getStatus()).isEqualTo(OfferStatus.PENDING_CURATION);
        assertThat(draftB.getAffiliateUrl()).isEqualTo("https://meli.la/blockedB");

        verify(telegramApiClient).sendAdminPhotoBytes(
                org.mockito.ArgumentMatchers.eq(fakeJpg),
                anyString(),
                org.mockito.ArgumentMatchers.contains("Mercado Livre bloqueou a leitura automática do preço"),
                org.mockito.ArgumentMatchers.eq("HTML")
        );

        // Admin responde com o preço ("299,90 por 199,90") -> publica imediatamente
        TelegramMessage promptRef = new TelegramMessage(995001L, new TelegramChat(999999L, "private", null, "bot"), null, null, null, null);
        TelegramUpdate replyPrice = new TelegramUpdate(
                3003L,
                new TelegramMessage(32L, new TelegramChat(999999L, "private", null, "admin"), null, "299,90 por 199,90", null, promptRef)
        );
        telegramBotHandler.handleUpdate(replyPrice);

        Offer publishedB = offerRepository.findById(draftB.getId()).orElseThrow();
        assertThat(publishedB.getStatus()).isEqualTo(OfferStatus.PUBLISHED);
        assertThat(publishedB.getPrice()).isEqualByComparingTo("199.90");
        assertThat(publishedB.getOriginalPrice()).isEqualByComparingTo("299.90");
        assertThat(publishedB.getDiscountPercent()).isEqualByComparingTo("33.34");

        verify(telegramApiClient).sendPublicChannelPhotoBytes(
                org.mockito.ArgumentMatchers.eq(fakeJpg),
                anyString(),
                org.mockito.ArgumentMatchers.contains("/ir/" + publishedB.getSlug() + "?src=tg"),
                org.mockito.ArgumentMatchers.eq("HTML")
        );
    }
}
