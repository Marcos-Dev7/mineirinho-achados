package br.com.mineirinho.achados.service;

import br.com.mineirinho.achados.domain.Offer;
import br.com.mineirinho.achados.domain.OfferStatus;
import br.com.mineirinho.achados.dto.OfferCardView;
import br.com.mineirinho.achados.repository.OfferRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Service
public class VitrineService {

    private static final int MAX_VITRINE_OFFERS = 30;

    private final OfferRepository offerRepository;
    private final CopyFormatterService copyFormatterService;

    public VitrineService(OfferRepository offerRepository, CopyFormatterService copyFormatterService) {
        this.offerRepository = offerRepository;
        this.copyFormatterService = copyFormatterService;
    }

    @Transactional(readOnly = true)
    public List<OfferCardView> listPublishedOffers(String searchQuery) {
        PageRequest limit = PageRequest.of(0, MAX_VITRINE_OFFERS);
        List<Offer> offers;
        if (searchQuery != null && !searchQuery.isBlank()) {
            offers = offerRepository.searchPublishedByTitle(OfferStatus.PUBLISHED, searchQuery.trim(), limit);
        } else {
            offers = offerRepository.findByStatusOrderByPublishedAtDesc(OfferStatus.PUBLISHED, limit);
        }
        return offers.stream().map(this::toCardView).toList();
    }

    private OfferCardView toCardView(Offer offer) {
        String title = offer.getTitleClean() != null && !offer.getTitleClean().isBlank()
                ? offer.getTitleClean()
                : copyFormatterService.cleanTitle(offer.getTitleRaw());

        boolean hasDiscount = copyFormatterService.hasDiscount(offer);
        int discountRounded = copyFormatterService.formatDiscountInt(offer.getDiscountPercent());
        String redirectPath = "/ir/" + offer.getSlug() + "?src=vitrine";

        return new OfferCardView(
                offer.getId(),
                title,
                offer.getImageUrl(),
                copyFormatterService.formatBrl(offer.getPrice()),
                copyFormatterService.formatBrl(offer.getOriginalPrice()),
                hasDiscount,
                discountRounded,
                offer.getDiscountPercent(),
                offer.isFull(),
                redirectPath,
                formatRelativeTime(offer.getPublishedAt())
        );
    }

    private String formatRelativeTime(OffsetDateTime publishedAt) {
        if (publishedAt == null) {
            return "Recente";
        }
        Duration diff = Duration.between(publishedAt, OffsetDateTime.now(ZoneOffset.UTC));
        long minutes = Math.max(0, diff.toMinutes());
        if (minutes < 1) {
            return "Agora";
        }
        if (minutes < 60) {
            return "Há " + minutes + " min";
        }
        long hours = diff.toHours();
        if (hours < 24) {
            return "Há " + hours + (hours == 1 ? " hora" : " horas");
        }
        long days = diff.toDays();
        return "Há " + days + (days == 1 ? " dia" : " dias");
    }
}
