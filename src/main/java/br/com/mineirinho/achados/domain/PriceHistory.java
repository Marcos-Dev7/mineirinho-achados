package br.com.mineirinho.achados.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Entity
@Table(name = "price_history")
public class PriceHistory {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "ml_item_id", nullable = false, length = 64)
    private String mlItemId;

    @Column(name = "price", nullable = false, precision = 12, scale = 2)
    private BigDecimal price;

    @Column(name = "original_price", nullable = false, precision = 12, scale = 2)
    private BigDecimal originalPrice;

    @Column(name = "recorded_at", nullable = false, updatable = false)
    private OffsetDateTime recordedAt;

    protected PriceHistory() {
    }

    public PriceHistory(String mlItemId, BigDecimal price, BigDecimal originalPrice) {
        this.mlItemId = mlItemId;
        this.price = price;
        this.originalPrice = originalPrice;
    }

    @PrePersist
    void prePersist() {
        if (this.recordedAt == null) {
            this.recordedAt = OffsetDateTime.now(ZoneOffset.UTC);
        }
    }

    public Long getId() {
        return id;
    }

    public String getMlItemId() {
        return mlItemId;
    }

    public BigDecimal getPrice() {
        return price;
    }

    public BigDecimal getOriginalPrice() {
        return originalPrice;
    }

    public OffsetDateTime getRecordedAt() {
        return recordedAt;
    }
}
