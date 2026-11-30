package br.com.mineirinho.achados.dto;

import java.math.BigDecimal;
import java.math.RoundingMode;

public record ScrapedProduct(
        String mlItemId,
        String titleRaw,
        BigDecimal price,
        BigDecimal originalPrice,
        BigDecimal discountPercent,
        String imageUrl,
        String permalink,
        boolean full
) {

    public static BigDecimal calculateDiscountPercent(BigDecimal originalPrice, BigDecimal price) {
        if (originalPrice == null || price == null
                || originalPrice.compareTo(BigDecimal.ZERO) <= 0
                || originalPrice.compareTo(price) <= 0) {
            return BigDecimal.ZERO.setScale(2, RoundingMode.HALF_UP);
        }
        return originalPrice.subtract(price)
                .multiply(new BigDecimal("100"))
                .divide(originalPrice, 2, RoundingMode.HALF_UP);
    }

    public boolean hasRealDiscount() {
        return originalPrice != null
                && price != null
                && originalPrice.compareTo(price) > 0
                && discountPercent != null
                && discountPercent.compareTo(BigDecimal.ZERO) > 0;
    }
}
