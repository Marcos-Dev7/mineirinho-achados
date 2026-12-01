package br.com.mineirinho.achados.scraper;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.dto.ScrapedProduct;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.io.OutputStream;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class MercadoLivreScraperServiceTest {

    private AppProperties props;
    private MercadoLivreScraperService scraperService;

    @BeforeEach
    void setUp() {
        props = new AppProperties(
                "http://localhost:8080",
                "Mineirinho Achados",
                "",
                "",
                "salt",
                new AppProperties.RadarProperties(false, "0 */30 * * * *", false, new BigDecimal("10.0"), 7, 30, 10, 20, false, 3),
                new AppProperties.ScraperProperties(10000, "Mozilla/5.0 Test", "https://api.mercadolibre.com", "", ""),
                new AppProperties.TelegramProperties(false, "https://api.telegram.org", "", "", "", 25),
                new AppProperties.WahaProperties(false, "http://waha:3000", "", "")
        );
        scraperService = new MercadoLivreScraperService(props, RestClient.builder().build(), new ObjectMapper());
    }

    @Test
    void shouldParsePolyCardAndClassicSearchItems() {
        String html = """
                <html><body>
                <ol class="ui-search-layout">
                  <li class="ui-search-layout__item">
                    <div class="poly-card">
                      <img data-src="https://http2.mlstatic.com/D_NQ_NP_123456-MLA-V.jpg" src="data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///yH5BAEAAAAALAAAAAABAAEAAAIBRAA7" />
                      <a class="poly-component__title" href="https://produto.mercadolivre.com.br/MLB-3912345678-fone-bluetooth-lenovo-gm2-pro-_JM?tracking_id=abc#position=1">
                        Fone Bluetooth Lenovo Gm2 Pro Gamer Baixa Latencia
                      </a>
                      <s class="andes-money-amount">
                        <span class="andes-money-amount__fraction">120</span>
                        <span class="andes-money-amount__cents">00</span>
                      </s>
                      <div class="poly-price__current">
                        <span class="andes-money-amount">
                          <span class="andes-money-amount__fraction">79</span>
                          <span class="andes-money-amount__cents">90</span>
                        </span>
                      </div>
                      <span class="poly-shipping--full">Enviado pelo FULL</span>
                    </div>
                  </li>
                  <li class="ui-search-layout__item">
                    <img src="https://http2.mlstatic.com/D_NQ_NP_987654-MLB-I.jpg" />
                    <a class="ui-search-item__group__element" href="https://produto.mercadolivre.com.br/MLB-4455667788-air-fryer-4l-_JM?matt_tool=123">
                      <h2 class="ui-search-item__title">Fritadeira Air Fryer 4L Preta 1500W</h2>
                    </a>
                    <div class="ui-search-price__second-line">
                      <span class="andes-money-amount">
                        <span class="andes-money-amount__fraction">249</span>
                        <span class="andes-money-amount__cents">90</span>
                      </span>
                    </div>
                  </li>
                </ol>
                </body></html>
                """;

        Document doc = Jsoup.parse(html);
        List<ScrapedProduct> products = scraperService.parseListingDocument(doc);

        assertThat(products).hasSize(2);

        ScrapedProduct first = products.get(0);
        assertThat(first.mlItemId()).isEqualTo("MLB3912345678");
        assertThat(first.price()).isEqualByComparingTo("79.90");
        assertThat(first.originalPrice()).isEqualByComparingTo("120.00");
        assertThat(first.discountPercent()).isEqualByComparingTo("33.42");
        assertThat(first.imageUrl()).isEqualTo("https://http2.mlstatic.com/D_NQ_NP_123456-MLA-O.jpg");
        assertThat(first.permalink()).isEqualTo("https://produto.mercadolivre.com.br/MLB-3912345678-fone-bluetooth-lenovo-gm2-pro-_JM");
        assertThat(first.full()).isTrue();

        ScrapedProduct second = products.get(1);
        assertThat(second.mlItemId()).isEqualTo("MLB4455667788");
        assertThat(second.price()).isEqualByComparingTo("249.90");
        assertThat(second.originalPrice()).isEqualByComparingTo("249.90");
        assertThat(second.discountPercent()).isEqualByComparingTo("0.00");
        assertThat(second.imageUrl()).isEqualTo("https://http2.mlstatic.com/D_NQ_NP_987654-MLB-O.jpg");
        assertThat(second.full()).isFalse();
    }

    @Test
    void shouldParseSearchResultsFromPreloadedStateAndJsonLd() {
        String html = """
                <html>
                <head>
                  <script type="application/ld+json">
                    {
                      "@context": "https://schema.org",
                      "@type": "ItemList",
                      "itemListElement": [
                        {
                          "@type": "ListItem",
                          "position": 1,
                          "item": {
                            "@type": "Product",
                            "name": "Echo Dot 5a Geracao Alexa",
                            "sku": "MLB5152535455",
                            "image": "https://http2.mlstatic.com/D_NQ_NP_555666-MLA-V.jpg",
                            "url": "https://www.mercadolivre.com.br/echo-dot-5/p/MLB5152535455?pdp_filters=item_id:MLB5152535455",
                            "offers": {
                              "@type": "Offer",
                              "price": 299.00,
                              "highPrice": 429.00
                            }
                          }
                        }
                      ]
                    }
                  </script>
                </head>
                <body>
                  <script>
                    window.__PRELOADED_STATE__ = {
                      "initialState": {
                        "results": [
                          {
                            "id": "MLB1122334455",
                            "title": "Fone QCY T13 ANC Bluetooth 5.3",
                            "price": 139.90,
                            "original_price": 219.90,
                            "permalink": "https://produto.mercadolivre.com.br/MLB-1122334455-fone-qcy-t13-anc-_JM?tracking=1",
                            "thumbnail": "https://http2.mlstatic.com/D_NQ_NP_223344-MLB-I.jpg",
                            "shipping": { "logistic_type": "fulfillment" }
                          }
                        ],
                        "polycards": [
                          {
                            "metadata": {
                              "id": "MLB6677889900",
                              "url": "www.mercadolivre.com.br/smartwatch-amazfit/p/MLB6677889900"
                            },
                            "pictures": {
                              "pictures": [{ "id": "998877-MLA12345_102026" }]
                            },
                            "components": [
                              { "type": "title", "title": { "text": "Smartwatch Amazfit GTS 4 Mini" } },
                              { "type": "price", "price": { "previous_price": { "value": 899.0 }, "current_price": { "value": 599.0 } } },
                              { "type": "shipping_v2", "shipping_v2": [{ "text": "Enviado pelo FULL" }] }
                            ]
                          }
                        ]
                      }
                    };
                  </script>
                </body>
                </html>
                """;

        Document doc = Jsoup.parse(html);
        List<ScrapedProduct> products = scraperService.parseListingDocument(doc);

        assertThat(products).hasSize(3);

        assertThat(products).extracting(ScrapedProduct::mlItemId)
                .containsExactly("MLB1122334455", "MLB6677889900", "MLB5152535455");

        ScrapedProduct preloadedClassic = products.get(0);
        assertThat(preloadedClassic.price()).isEqualByComparingTo("139.90");
        assertThat(preloadedClassic.originalPrice()).isEqualByComparingTo("219.90");
        assertThat(preloadedClassic.discountPercent()).isEqualByComparingTo("36.38");
        assertThat(preloadedClassic.imageUrl()).isEqualTo("https://http2.mlstatic.com/D_NQ_NP_223344-MLB-O.jpg");
        assertThat(preloadedClassic.full()).isTrue();

        ScrapedProduct preloadedPolycard = products.get(1);
        assertThat(preloadedPolycard.titleRaw()).isEqualTo("Smartwatch Amazfit GTS 4 Mini");
        assertThat(preloadedPolycard.price()).isEqualByComparingTo("599.00");
        assertThat(preloadedPolycard.originalPrice()).isEqualByComparingTo("899.00");
        assertThat(preloadedPolycard.permalink()).isEqualTo("https://www.mercadolivre.com.br/smartwatch-amazfit/p/MLB6677889900");
        assertThat(preloadedPolycard.imageUrl()).isEqualTo("https://http2.mlstatic.com/D_NQ_NP_998877-MLA12345_102026-O.jpg");
        assertThat(preloadedPolycard.full()).isTrue();

        ScrapedProduct jsonLdItem = products.get(2);
        assertThat(jsonLdItem.titleRaw()).isEqualTo("Echo Dot 5a Geracao Alexa");
        assertThat(jsonLdItem.price()).isEqualByComparingTo("299.00");
        assertThat(jsonLdItem.originalPrice()).isEqualByComparingTo("429.00");
        assertThat(jsonLdItem.imageUrl()).isEqualTo("https://http2.mlstatic.com/D_NQ_NP_555666-MLA-O.jpg");
    }

    @Test
    void shouldParseIndividualProductPage() {
        String html = """
                <html>
                <head>
                  <link rel="canonical" href="https://www.mercadolivre.com.br/smartwatch-amazfit-bip-5/p/MLB27481920?pdp_filters=x" />
                  <meta property="og:image" content="https://http2.mlstatic.com/D_NQ_NP_777888-MLA-I.jpg" />
                </head>
                <body>
                  <h1 class="ui-pdp-title">Smartwatch Amazfit Bip 5 GPS Integrado Alexa</h1>
                  <div class="ui-pdp-price__main-container">
                    <s class="ui-pdp-price__original-value">
                      <span class="andes-money-amount__fraction">599</span>
                      <span class="andes-money-amount__cents">00</span>
                    </s>
                    <div class="ui-pdp-price__second-line">
                      <span class="andes-money-amount">
                        <span class="andes-money-amount__fraction">399</span>
                        <span class="andes-money-amount__cents">90</span>
                      </span>
                    </div>
                  </div>
                  <svg class="ui-pdp-icon--full" aria-label="Full"></svg>
                </body>
                </html>
                """;

        Document doc = Jsoup.parse(html);
        ScrapedProduct product = scraperService.parseProductDocument(
                doc,
                "https://www.mercadolivre.com.br/smartwatch-amazfit-bip-5/p/MLB27481920?utm_source=x"
        );

        assertThat(product.mlItemId()).isEqualTo("MLB27481920");
        assertThat(product.titleRaw()).isEqualTo("Smartwatch Amazfit Bip 5 GPS Integrado Alexa");
        assertThat(product.price()).isEqualByComparingTo("399.90");
        assertThat(product.originalPrice()).isEqualByComparingTo("599.00");
        assertThat(product.discountPercent()).isEqualByComparingTo("33.24");
        assertThat(product.imageUrl()).isEqualTo("https://http2.mlstatic.com/D_NQ_NP_777888-MLA-O.jpg");
        assertThat(product.permalink()).isEqualTo("https://www.mercadolivre.com.br/smartwatch-amazfit-bip-5/p/MLB27481920");
        assertThat(product.full()).isTrue();
    }

    @Test
    void shouldParseSocialRedirectedPageWithPolyCardAndOpenGraphFallback() {
        String socialHtml = """
                <html>
                <head>
                  <meta property="og:title" content="Moldura 50x70 com Acetato Clic Store - R$ 62,99" />
                  <meta property="og:image" content="https://http2.mlstatic.com/D_NQ_NP_711911-MLA118487442462_102026-P.webp" />
                  <meta property="og:url" content="https://www.mercadolivre.com.br/social/markinvp10?ref=abc" />
                </head>
                <body>
                  <script>
                    var state = {"pictures":[{"id":"945684-MLB106680862616_022026"}],"signal":{"item_id":"MLB7881306420"}};
                  </script>
                  <div class="poly-card poly-card--list poly-card--xlarge">
                    <img class="poly-component__picture" src="https://http2.mlstatic.com/D_Q_NP_2X_711911-MLA118487442462_102026-V.webp" />
                    <a class="poly-component__title" href="https://www.mercadolivre.com.br/moldura-50x70/p/MLB80919816?pdp_filters=item_id%3AMLB7881306420#tracking=1">
                      Moldura 50x70 com Acetato Clic Store
                    </a>
                    <s class="andes-money-amount poly-price__previous">
                      <span class="andes-money-amount__fraction">68</span>
                      <span class="andes-money-amount__cents">80</span>
                    </s>
                    <div class="poly-price__current">
                      <span class="andes-money-amount">
                        <span class="andes-money-amount__fraction">62</span>
                        <span class="andes-money-amount__cents">99</span>
                      </span>
                    </div>
                  </div>
                  <div class="poly-card">
                    <a class="poly-component__title" href="https://produto.mercadolivre.com.br/MLB-9999999999-recomendado">Recomendado</a>
                    <span class="poly-shipping--full">Enviado pelo FULL</span>
                  </div>
                </body>
                </html>
                """;

        Document doc = Jsoup.parse(socialHtml);
        ScrapedProduct product = scraperService.parseProductDocument(
                doc,
                "https://www.mercadolivre.com.br/social/markinvp10?matt_word=markinvp10"
        );

        assertThat(product.mlItemId()).isEqualTo("MLB7881306420");
        assertThat(product.titleRaw()).isEqualTo("Moldura 50x70 com Acetato Clic Store");
        assertThat(product.price()).isEqualByComparingTo("62.99");
        assertThat(product.originalPrice()).isEqualByComparingTo("68.80");
        assertThat(product.discountPercent()).isEqualByComparingTo("8.44");
        assertThat(product.imageUrl()).isEqualTo("https://http2.mlstatic.com/D_NQ_NP_711911-MLA118487442462_102026-O.jpg");
        assertThat(product.permalink()).isEqualTo("https://www.mercadolivre.com.br/moldura-50x70/p/MLB80919816");
        assertThat(product.full()).isFalse();
    }

    @Test
    void shouldParseProductFallbackFromJsonLdAndOpenGraphMetaTags() {
        String html = """
                <html>
                <head>
                  <meta property="og:title" content="Cafeteira Expresso Oster Compacta - R$ 449,90" />
                  <meta property="og:image" content="https://http2.mlstatic.com/D_NQ_NP_443322-MLA-V.jpg" />
                  <meta property="product:price:amount" content="449.90" />
                  <script type="application/ld+json">
                    {
                      "@context": "https://schema.org",
                      "@type": "Product",
                      "name": "Cafeteira Expresso Oster Compacta 15 Bar",
                      "sku": "MLB876543210",
                      "url": "https://produto.mercadolivre.com.br/MLB-876543210-cafeteira-oster-_JM",
                      "offers": {
                        "@type": "Offer",
                        "price": "449.90",
                        "highPrice": "599.90"
                      }
                    }
                  </script>
                </head>
                <body>
                  <div>{"item_id":"MLB876543210"}</div>
                </body>
                </html>
                """;

        Document doc = Jsoup.parse(html);
        ScrapedProduct product = scraperService.parseProductDocument(doc, "https://www.mercadolivre.com.br/social/perfil");

        assertThat(product.mlItemId()).isEqualTo("MLB876543210");
        assertThat(product.titleRaw()).isEqualTo("Cafeteira Expresso Oster Compacta 15 Bar");
        assertThat(product.price()).isEqualByComparingTo("449.90");
        assertThat(product.originalPrice()).isEqualByComparingTo("599.90");
        assertThat(product.discountPercent()).isEqualByComparingTo("25.00");
        assertThat(product.imageUrl()).isEqualTo("https://http2.mlstatic.com/D_NQ_NP_443322-MLA-O.jpg");
        assertThat(product.permalink()).isEqualTo("https://produto.mercadolivre.com.br/MLB-876543210-cafeteira-oster-_JM");
    }

    @Test
    void shouldFollowRedirectsAndUsePublicItemsApiFirstWithHtmlFallback() throws Exception {
        String redirectedHtml = """
                <html>
                <head>
                  <meta property="og:title" content="Mouse Logitech MX Master 3S - R$ 529,00" />
                  <meta property="og:image" content="https://http2.mlstatic.com/D_NQ_NP_101010-MLA-P.webp" />
                  <meta property="product:price:amount" content="529.00" />
                </head>
                <body>
                  <a href="https://produto.mercadolivre.com.br/MLB-123456789-mouse-logitech-_JM">Ver produto</a>
                  <script>var payload = {"item_id":"MLB123456789"};</script>
                </body>
                </html>
                """;

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            int port = server.getAddress().getPort();
            server.createContext("/meli-short", exchange -> {
                exchange.getResponseHeaders().add("Location", "http://127.0.0.1:" + port + "/social/teste");
                exchange.sendResponseHeaders(302, -1);
                exchange.close();
            });
            server.createContext("/social/teste", exchange -> {
                byte[] bytes = redirectedHtml.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/html; charset=UTF-8");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.start();

            String shortUrl = "http://127.0.0.1:" + port + "/meli-short";

            // Camada 1: API pública responde 200
            RestClient.Builder apiOkBuilder = RestClient.builder().baseUrl("https://api.mercadolibre.com");
            MockRestServiceServer okServer = MockRestServiceServer.bindTo(apiOkBuilder).build();
            okServer.expect(requestTo("https://api.mercadolibre.com/items/MLB123456789"))
                    .andExpect(method(HttpMethod.GET))
                    .andRespond(withSuccess("""
                            {
                              "id": "MLB123456789",
                              "title": "Mouse Sem Fio Logitech MX Master 3S",
                              "price": 499.90,
                              "original_price": 699.90,
                              "permalink": "https://produto.mercadolivre.com.br/MLB-123456789-mouse-logitech-mx-master-3s-_JM?tracking=99",
                              "pictures": [
                                { "secure_url": "https://http2.mlstatic.com/D_NQ_NP_999111-MLA-V.jpg" }
                              ],
                              "shipping": { "logistic_type": "fulfillment" }
                            }
                            """, MediaType.APPLICATION_JSON));

            MercadoLivreScraperService serviceWithApi = new MercadoLivreScraperService(props, apiOkBuilder.build(), new ObjectMapper());
            ScrapedProduct fromApi = serviceWithApi.scrapeProductPage(shortUrl);
            okServer.verify();

            assertThat(fromApi.mlItemId()).isEqualTo("MLB123456789");
            assertThat(fromApi.titleRaw()).isEqualTo("Mouse Sem Fio Logitech MX Master 3S");
            assertThat(fromApi.price()).isEqualByComparingTo("499.90");
            assertThat(fromApi.originalPrice()).isEqualByComparingTo("699.90");
            assertThat(fromApi.imageUrl()).isEqualTo("https://http2.mlstatic.com/D_NQ_NP_999111-MLA-O.jpg");
            assertThat(fromApi.permalink()).isEqualTo("https://produto.mercadolivre.com.br/MLB-123456789-mouse-logitech-mx-master-3s-_JM");
            assertThat(fromApi.full()).isTrue();

            // Camada 2: API pública falha (403) -> fallback HTML/OpenGraph
            RestClient.Builder apiFailBuilder = RestClient.builder().baseUrl("https://api.mercadolibre.com");
            MockRestServiceServer failServer = MockRestServiceServer.bindTo(apiFailBuilder).build();
            failServer.expect(requestTo("https://api.mercadolibre.com/items/MLB123456789"))
                    .andExpect(method(HttpMethod.GET))
                    .andRespond(withStatus(HttpStatus.FORBIDDEN));

            MercadoLivreScraperService serviceWithFallback = new MercadoLivreScraperService(props, apiFailBuilder.build(), new ObjectMapper());
            ScrapedProduct fromFallback = serviceWithFallback.scrapeProductPage(shortUrl);
            failServer.verify();

            assertThat(fromFallback.mlItemId()).isEqualTo("MLB123456789");
            assertThat(fromFallback.titleRaw()).isEqualTo("Mouse Logitech MX Master 3S");
            assertThat(fromFallback.price()).isEqualByComparingTo("529.00");
            assertThat(fromFallback.imageUrl()).isEqualTo("https://http2.mlstatic.com/D_NQ_NP_101010-MLA-O.jpg");
            assertThat(fromFallback.permalink()).isEqualTo("https://produto.mercadolivre.com.br/MLB-123456789-mouse-logitech-_JM");
        } finally {
            server.stop(0);
        }
    }

    @Test
    void shouldExtractMainAndUpToThreeDiscountedRelatedFromSocialPage() throws Exception {
        String socialHtml = """
                <html>
                <head>
                  <meta property="og:title" content="Moldura 50x70 Clic Store - R$ 62,99" />
                  <meta property="og:image" content="https://http2.mlstatic.com/D_NQ_NP_711911-MLA-P.webp" />
                </head>
                <body>
                  <script>
                    var first = {"polycards":[{"metadata":{"id":"MLB7881306420","url":"www.mercadolivre.com.br/moldura/p/MLB80919816"},"pictures":{"pictures":[{"id":"711911-MLA"}]},"components":[{"type":"title","title":{"text":"Moldura 50x70 Clic Store"}},{"type":"price","price":{"previous_price":{"value":68.80},"current_price":{"value":62.99}}}]}]};
                    var recos = {"polycards":[
                      {"metadata":{"id":"MLB1001001","url":"produto.mercadolivre.com.br/MLB-1001001-sem-desconto"},"pictures":{"pictures":[{"id":"1001-MLA"}]},"components":[{"type":"title","title":{"text":"Item Sem Desconto"}},{"type":"price","price":{"current_price":{"value":50.00}}}]},
                      {"metadata":{"id":"MLB1002002","url":"produto.mercadolivre.com.br/MLB-1002002-desc-10"},"pictures":{"pictures":[{"id":"1002-MLA"}]},"components":[{"type":"title","title":{"text":"Item 10 Off"}},{"type":"price","price":{"previous_price":{"value":100.00},"current_price":{"value":90.00}}}]},
                      {"metadata":{"id":"MLB1003003","url":"produto.mercadolivre.com.br/MLB-1003003-desc-40"},"pictures":{"pictures":[{"id":"1003-MLA"}]},"components":[{"type":"title","title":{"text":"Item 40 Off"}},{"type":"price","price":{"previous_price":{"value":100.00},"current_price":{"value":60.00}}}]},
                      {"metadata":{"id":"MLB1004004","url":"produto.mercadolivre.com.br/MLB-1004004-desc-25"},"pictures":{"pictures":[{"id":"1004-MLA"}]},"components":[{"type":"title","title":{"text":"Item 25 Off"}},{"type":"price","price":{"previous_price":{"value":100.00},"current_price":{"value":75.00}}}]},
                      {"metadata":{"id":"MLB1005005","url":"produto.mercadolivre.com.br/MLB-1005005-desc-15"},"pictures":{"pictures":[{"id":"1005-MLA"}]},"components":[{"type":"title","title":{"text":"Item 15 Off"}},{"type":"price","price":{"previous_price":{"value":100.00},"current_price":{"value":85.00}}}]}
                    ]};
                  </script>
                </body>
                </html>
                """;

        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        try {
            int port = server.getAddress().getPort();
            server.createContext("/social/recos", exchange -> {
                byte[] bytes = socialHtml.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "text/html; charset=UTF-8");
                exchange.sendResponseHeaders(200, bytes.length);
                try (OutputStream os = exchange.getResponseBody()) {
                    os.write(bytes);
                }
            });
            server.start();

            RestClient.Builder apiFailBuilder = RestClient.builder().baseUrl("https://api.mercadolibre.com");
            MockRestServiceServer failServer = MockRestServiceServer.bindTo(apiFailBuilder).build();
            failServer.expect(requestTo("https://api.mercadolibre.com/items/MLB7881306420"))
                    .andExpect(method(HttpMethod.GET))
                    .andRespond(withStatus(HttpStatus.FORBIDDEN));

            MercadoLivreScraperService service = new MercadoLivreScraperService(props, apiFailBuilder.build(), new ObjectMapper());
            MercadoLivreScraperService.SocialPageResult result =
                    service.scrapeProductWithRelated("http://127.0.0.1:" + port + "/social/recos", 3);
            failServer.verify();

            assertThat(result.mainProduct().mlItemId()).isEqualTo("MLB7881306420");
            assertThat(result.mainProduct().price()).isEqualByComparingTo("62.99");

            assertThat(result.relatedDiscountedProducts()).hasSize(3);
            assertThat(result.relatedDiscountedProducts())
                    .extracting(ScrapedProduct::mlItemId)
                    .containsExactly("MLB1003003", "MLB1004004", "MLB1005005");
        } finally {
            server.stop(0);
        }
    }
}
