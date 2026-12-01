package br.com.mineirinho.achados.service;

import br.com.mineirinho.achados.domain.Offer;
import br.com.mineirinho.achados.repository.OfferRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CopyFormatterServiceTest {

    @Mock
    private OfferRepository offerRepository;

    private CopyFormatterService formatter;

    @BeforeEach
    void setUp() {
        formatter = new CopyFormatterService(offerRepository);
    }

    @Test
    void shouldCleanSeoNoiseAndRespectMaxLength() {
        String raw = "Fone De Ouvido Bluetooth Lenovo GM2 Pro Gamer Baixa Latência 100% Original Envio Imediato Nota Fiscal Pronta Entrega";
        String cleaned = formatter.cleanTitle(raw);

        assertThat(cleaned.length()).isLessThanOrEqualTo(65);
        assertThat(cleaned).doesNotContainIgnoringCase("Envio Imediato");
        assertThat(cleaned).doesNotContainIgnoringCase("Nota Fiscal");
        assertThat(cleaned).contains("Lenovo GM2 Pro");
    }

    @Test
    void shouldValidateAffiliateAndProductUrlsProperly() {
        assertThat(formatter.isValidAffiliateUrl("https://mercadolivre.com/sec/1Ab2Cd3")).isTrue();
        assertThat(formatter.isValidAffiliateUrl("https://mercadolivre.com.br/sec/1Ab2Cd3")).isTrue();
        assertThat(formatter.isValidAffiliateUrl("https://www.mercadolivre.com/sec/xyz987")).isTrue();
        assertThat(formatter.isValidAffiliateUrl("https://meli.la/2XyZ99")).isTrue();
        assertThat(formatter.isValidAffiliateUrl("https://produto.mercadolivre.com.br/MLB-1234567")).isFalse();
        assertThat(formatter.isValidAffiliateUrl("https://evil.com/sec/123")).isFalse();

        assertThat(formatter.isMercadoLivreProductUrl("https://produto.mercadolivre.com.br/MLB-1234567")).isTrue();
        assertThat(formatter.isMercadoLivreProductUrl("https://www.mercadolivre.com.br/item/p/MLB123456")).isTrue();
        assertThat(formatter.isMercadoLivreProductUrl("https://meli.la/2XyZ99")).isTrue();
        assertThat(formatter.isMercadoLivreProductUrl("https://mercadolivre.com/sec/1Ab2Cd3")).isFalse();
        assertThat(formatter.isMercadoLivreProductUrl("https://mercadolivre.com.br/sec/1Ab2Cd3")).isFalse();
    }

    @Test
    void shouldGenerateUniqueSlugAndPersuasiveCopies() {
        when(offerRepository.existsBySlug(anyString())).thenReturn(false);

        String slug = formatter.generateUniqueSlug("Fone Bluetooth Lenovo GM2 Pro");
        assertThat(slug).matches("^fone-bluetooth-lenovo-gm2-pro-[a-z0-9]{4}$");

        Offer offer = new Offer();
        offer.setMlItemId("MLB123456789");
        offer.setTitleRaw("Fone Bluetooth Lenovo GM2 Pro");
        offer.setTitleClean("Fone Bluetooth Lenovo GM2 Pro");
        offer.setOriginalPrice(new BigDecimal("120.00"));
        offer.setPrice(new BigDecimal("79.90"));
        offer.setDiscountPercent(new BigDecimal("33.42"));
        offer.setFull(true);

        String tgCopy = formatter.buildTelegramChannelCopy(offer, "https://achados.teste/ir/" + slug + "?src=tg");
        String wppCopy = formatter.buildWhatsAppCopy(offer, "https://achados.teste/ir/" + slug + "?src=wpp");

        assertThat(tgCopy).contains("33% OFF", "<s>R$ 120,00</s>", "<b>R$ 79,90</b>", "?src=tg");
        assertThat(wppCopy).contains("33% OFF", "~R$ 120,00~", "*R$ 79,90*", "?src=wpp");
    }

    @Test
    void shouldExtractPricesAndTitleFromTelegramCaptionAndReply() {
        var dePor = formatter.extractPricesFromCaption(
                "Fone Bluetooth JBL Tune 520BT De R$ 299,90 por R$ 189,90 https://meli.la/2n22xuZ"
        ).orElseThrow();
        assertThat(dePor.originalPrice()).isEqualByComparingTo("299.90");
        assertThat(dePor.price()).isEqualByComparingTo("189.90");
        assertThat(formatter.extractTitleFromMessage(
                "Fone Bluetooth JBL Tune 520BT De R$ 299,90 por R$ 189,90 https://meli.la/2n22xuZ",
                "https://meli.la/2n22xuZ"
        )).isEqualTo("Fone Bluetooth JBL Tune 520BT");

        var singleBrl = formatter.extractPricesFromCaption("Smartwatch Amazfit R$ 399,00 https://meli.la/abc").orElseThrow();
        assertThat(singleBrl.price()).isEqualByComparingTo("399.00");
        assertThat(singleBrl.originalPrice()).isEqualByComparingTo("399.00");

        // Números no título (ex: 50x70, 15, 128GB) NÃO devem ser confundidos com preço
        assertThat(formatter.extractPricesFromCaption("Moldura 50x70 iPhone 15 128GB https://meli.la/abc")).isEmpty();
        assertThat(formatter.extractTitleFromMessage(
                "Moldura 50x70 iPhone 15 128GB https://meli.la/abc",
                "https://meli.la/abc"
        )).isEqualTo("Moldura 50x70 iPhone 15 128GB");

        // Reply apenas com valor numérico
        var bareReply = formatter.extractPricesFromReply("49,90").orElseThrow();
        assertThat(bareReply.price()).isEqualByComparingTo("49.90");
        assertThat(bareReply.originalPrice()).isEqualByComparingTo("49.90");

        var dePorReply = formatter.extractPricesFromReply("79,90 por 49,90").orElseThrow();
        assertThat(dePorReply.originalPrice()).isEqualByComparingTo("79.90");
        assertThat(dePorReply.price()).isEqualByComparingTo("49.90");
    }
}
