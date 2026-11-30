package br.com.mineirinho.achados.repository;

import br.com.mineirinho.achados.domain.PriceHistory;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.Optional;

public interface PriceHistoryRepository extends JpaRepository<PriceHistory, Long> {

    @Query("""
            SELECT MIN(ph.price)
            FROM PriceHistory ph
            WHERE ph.mlItemId = :mlItemId
              AND ph.recordedAt >= :since
            """)
    Optional<BigDecimal> findMinPriceSince(@Param("mlItemId") String mlItemId,
                                           @Param("since") OffsetDateTime since);
}
