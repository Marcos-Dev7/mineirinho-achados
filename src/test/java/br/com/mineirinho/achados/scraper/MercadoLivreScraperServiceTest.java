package br.com.mineirinho.achados.scraper;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.dto.ScrapedProduct;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class MercadoLivreScraperServiceTest {

    private MercadoLivreScraperService scraperService;

    @BeforeEach
    void setUp() {
        AppProperties props = new AppProperties(
                "http://localhost:8080",
                "Mineirinho Achados",
                "",
                "",
                "salt",
                new AppProperties.RadarProperties(false, "0 */30 * * * *", true, new BigDecimal("20.0"), 7, 30, 10, 20, false, 3),
                new AppProperties.ScraperProperties(10000, "Mozilla/5.0 Test", "https://api.mercadolibre.com"),
                new AppProperties.TelegramProperties(false, "https://api.telegram.org", "", "", "", 25)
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
}
