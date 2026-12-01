package br.com.mineirinho.achados.service;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.domain.Offer;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class WahaWhatsAppServiceTest {

    private AppProperties buildProps(String baseUrl, boolean wahaEnabled, String apiKey, String groupId) {
        return new AppProperties(
                baseUrl,
                "Mineirinho Achados",
                "",
                "",
                "salt",
                new AppProperties.RadarProperties(false, "0 */30 * * * *", false, new BigDecimal("10.0"), 7, 30, 10, 20, false, 3),
                new AppProperties.ScraperProperties(10000, "Mozilla/5.0", "https://api.mercadolibre.com", "", ""),
                new AppProperties.TelegramProperties(false, "https://api.telegram.org", "", "", "", 25),
                new AppProperties.WahaProperties(wahaEnabled, "http://waha:3000", apiKey, groupId)
        );
    }

    private Offer buildOffer(String imageUrl) {
        Offer offer = new Offer();
        offer.setMlItemId("MLB123456789");
        offer.setTitleRaw("Fone JBL Tune 520BT");
        offer.setImageUrl(imageUrl);
        return offer;
    }

    @Test
    void shouldSkipWhenWahaDisabled() {
        RestClient.Builder builder = RestClient.builder().baseUrl("http://waha:3000");
        MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();

        WahaWhatsAppService service = new WahaWhatsAppService(
                buildProps("https://mineirinhoachados.cloud", false, "secret-key", "120363000@g.us"),
                builder.build()
        );

        boolean sent = service.sendOffer(buildOffer("https://http2.mlstatic.com/img-O.jpg"), "Oferta!");
        assertThat(sent).isFalse();
        server.verify();
    }

    @Test
    void shouldSendImageWithApiKeyAndFallbackToSendTextOnImageFailure() {
        RestClient.Builder builder1 = RestClient.builder().baseUrl("http://waha:3000");
        MockRestServiceServer server1 = MockRestServiceServer.bindTo(builder1).build();
        server1.expect(requestTo("http://waha:3000/api/sendImage"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Api-Key", "waha-secret"))
                .andExpect(jsonPath("$.session").value("default"))
                .andExpect(jsonPath("$.chatId").value("120363000@g.us"))
                .andExpect(jsonPath("$.file.url").value("https://http2.mlstatic.com/img-O.jpg"))
                .andExpect(jsonPath("$.caption").value("Texto oferta https://mineirinhoachados.cloud/ir/abc?src=wpp"))
                .andRespond(withSuccess("{\"id\":\"msg1\"}", MediaType.APPLICATION_JSON));

        WahaWhatsAppService service1 = new WahaWhatsAppService(
                buildProps("https://mineirinhoachados.cloud", true, "waha-secret", "120363000@g.us"),
                builder1.build()
        );

        assertThat(service1.sendOffer(
                buildOffer("https://http2.mlstatic.com/img-O.jpg"),
                "Texto oferta https://mineirinhoachados.cloud/ir/abc?src=wpp"
        )).isTrue();
        server1.verify();

        // Quando sendImage falha -> fallback para sendText
        RestClient.Builder builder2 = RestClient.builder().baseUrl("http://waha:3000");
        MockRestServiceServer server2 = MockRestServiceServer.bindTo(builder2).build();
        server2.expect(requestTo("http://waha:3000/api/sendImage"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));
        server2.expect(requestTo("http://waha:3000/api/sendText"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("X-Api-Key", "waha-secret"))
                .andExpect(jsonPath("$.session").value("default"))
                .andExpect(jsonPath("$.chatId").value("120363000@g.us"))
                .andExpect(jsonPath("$.text").value("Texto oferta"))
                .andRespond(withSuccess("{\"id\":\"msg2\"}", MediaType.APPLICATION_JSON));

        WahaWhatsAppService service2 = new WahaWhatsAppService(
                buildProps("https://mineirinhoachados.cloud", true, "waha-secret", "120363000@g.us"),
                builder2.build()
        );

        assertThat(service2.sendOffer(buildOffer("https://http2.mlstatic.com/img-O.jpg"), "Texto oferta")).isTrue();
        server2.verify();
    }

    @Test
    void shouldResolveHttpsMediaUrlAndHandleNetworkFailureGracefully() {
        // /media/xxx com APP_BASE_URL https://... deve usar sendImage com URL completa
        RestClient.Builder builder1 = RestClient.builder().baseUrl("http://waha:3000");
        MockRestServiceServer server1 = MockRestServiceServer.bindTo(builder1).build();
        server1.expect(requestTo("http://waha:3000/api/sendImage"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.file.url").value("https://mineirinhoachados.cloud/media/abc123"))
                .andRespond(withSuccess("{\"id\":\"msg3\"}", MediaType.APPLICATION_JSON));

        WahaWhatsAppService service1 = new WahaWhatsAppService(
                buildProps("https://mineirinhoachados.cloud", true, "", "120363000@g.us"),
                builder1.build()
        );
        assertThat(service1.sendOffer(buildOffer("/media/abc123"), "Copy WhatsApp")).isTrue();
        server1.verify();

        // Sem imagem + erro 503 no sendText -> retorna false sem lançar exceção
        RestClient.Builder builder2 = RestClient.builder().baseUrl("http://waha:3000");
        MockRestServiceServer server2 = MockRestServiceServer.bindTo(builder2).build();
        server2.expect(requestTo("http://waha:3000/api/sendText"))
                .andExpect(method(HttpMethod.POST))
                .andRespond(withStatus(HttpStatus.SERVICE_UNAVAILABLE));

        WahaWhatsAppService service2 = new WahaWhatsAppService(
                buildProps("http://localhost:8080", true, "", "120363000@g.us"),
                builder2.build()
        );
        assertThat(service2.sendOffer(buildOffer(null), "Copy WhatsApp")).isFalse();
        server2.verify();

        // URL http:// pública também usa sendImage
        RestClient.Builder builder3 = RestClient.builder().baseUrl("http://waha:3000");
        MockRestServiceServer server3 = MockRestServiceServer.bindTo(builder3).build();
        server3.expect(requestTo("http://waha:3000/api/sendImage"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(jsonPath("$.file.url").value("http://cdn.exemplo.com/foto.jpg"))
                .andRespond(withSuccess("{\"id\":\"msg4\"}", MediaType.APPLICATION_JSON));

        WahaWhatsAppService service3 = new WahaWhatsAppService(
                buildProps("https://mineirinhoachados.cloud", true, "", "120363000@g.us"),
                builder3.build()
        );
        assertThat(service3.sendOffer(buildOffer("http://cdn.exemplo.com/foto.jpg"), "Copy WhatsApp")).isTrue();
        server3.verify();
    }
}
