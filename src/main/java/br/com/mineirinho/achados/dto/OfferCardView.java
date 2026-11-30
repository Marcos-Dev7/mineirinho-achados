package br.com.mineirinho.achados.dto;

import java.math.BigDecimal;

public record OfferCardView(
        Long id,
        String title,
        String imageUrl,
        String priceFormatted,
        String originalPriceFormatted,
        boolean hasDiscount,
        int discountRounded,
        BigDecimal discountPercent,
        boolean full,
        String redirectPath,
        String publishedRelative
) {
}
