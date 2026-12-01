package br.com.mineirinho.achados;

import br.com.mineirinho.achados.bot.TelegramApiClient;
import br.com.mineirinho.achados.bot.TelegramBotHandler;
import br.com.mineirinho.achados.domain.MonitoredTarget;
import br.com.mineirinho.achados.domain.Offer;
import br.com.mineirinho.achados.domain.OfferStatus;
import br.com.mineirinho.achados.dto.ScrapedProduct;
import br.com.mineirinho.achados.dto.TelegramDtos.TelegramChat;
import br.com.mineirinho.achados.dto.TelegramDtos.TelegramMessage;
import br.com.mineirinho.achados.dto.TelegramDtos.TelegramUpdate;
import br.com.mineirinho.achados.repository.ClickEventRepository;
import br.com.mineirinho.achados.repository.OfferRepository;
import br.com.mineirinho.achados.scraper.MercadoLivreScraperService;
import br.com.mineirinho.achados.service.MonitoredTargetService;
import br.com.mineirinho.achados.service.OfferCurationService;
import br.com.mineirinho.achados.service.OfferRadarScheduler;
import br.com.mineirinho.achados.service.PriceHistoryService;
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

        // 7. Vitrine Web exibe oferta publicada e botões sociais
        mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Air Fryer Mondial 4L")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("/ir/" + slug + "?src=vitrine")))
                .andExpect(content().string(org.hamcrest.Matchers.containsString("Grupo VIP WhatsApp")));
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
}
