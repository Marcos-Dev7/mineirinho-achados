package br.com.mineirinho.achados.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;

@Entity
@Table(name = "click_events")
public class ClickEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "offer_id", nullable = false)
    private Offer offer;

    @Column(name = "source", nullable = false, length = 64)
    private String source = "direct";

    @Column(name = "visitor_hash", nullable = false, length = 64)
    private String visitorHash;

    @Column(name = "user_agent", length = 512)
    private String userAgent;

    @Column(name = "clicked_at", nullable = false, updatable = false)
    private OffsetDateTime clickedAt;

    protected ClickEvent() {
    }

    public ClickEvent(Offer offer, String source, String visitorHash, String userAgent) {
        this.offer = offer;
        this.source = source;
        this.visitorHash = visitorHash;
        this.userAgent = userAgent;
    }

    @PrePersist
    void prePersist() {
        if (this.clickedAt == null) {
            this.clickedAt = OffsetDateTime.now(ZoneOffset.UTC);
        }
    }

    public Long getId() {
        return id;
    }

    public Offer getOffer() {
        return offer;
    }

    public String getSource() {
        return source;
    }

    public String getVisitorHash() {
        return visitorHash;
    }

    public String getUserAgent() {
        return userAgent;
    }

    public OffsetDateTime getClickedAt() {
        return clickedAt;
    }
}
