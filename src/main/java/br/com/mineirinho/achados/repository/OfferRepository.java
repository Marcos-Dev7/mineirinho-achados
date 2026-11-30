package br.com.mineirinho.achados.repository;

import br.com.mineirinho.achados.domain.Offer;
import br.com.mineirinho.achados.domain.OfferStatus;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface OfferRepository extends JpaRepository<Offer, Long> {

    Optional<Offer> findBySlugAndStatus(String slug, OfferStatus status);

    boolean existsBySlug(String slug);

    Optional<Offer> findByTelegramAdminMessageId(Long telegramAdminMessageId);

    @Query("""
            SELECT COUNT(o) > 0
            FROM Offer o
            WHERE o.mlItemId = :mlItemId
              AND o.status IN :statuses
              AND (o.createdAt >= :since OR (o.publishedAt IS NOT NULL AND o.publishedAt >= :since))
            """)
    boolean existsRecentByMlItemIdAndStatuses(@Param("mlItemId") String mlItemId,
                                              @Param("statuses") Collection<OfferStatus> statuses,
                                              @Param("since") OffsetDateTime since);

    List<Offer> findByStatusOrderByPublishedAtDesc(OfferStatus status, Pageable pageable);

    @Query("""
            SELECT o
            FROM Offer o
            WHERE o.status = :status
              AND (LOWER(COALESCE(o.titleClean, '')) LIKE LOWER(CONCAT('%', :query, '%'))
                OR LOWER(o.titleRaw) LIKE LOWER(CONCAT('%', :query, '%')))
            ORDER BY o.publishedAt DESC
            """)
    List<Offer> searchPublishedByTitle(@Param("status") OfferStatus status,
                                       @Param("query") String query,
                                       Pageable pageable);

    long countByCreatedAtGreaterThanEqual(OffsetDateTime since);

    long countByStatusAndPublishedAtGreaterThanEqual(OfferStatus status, OffsetDateTime since);
}
