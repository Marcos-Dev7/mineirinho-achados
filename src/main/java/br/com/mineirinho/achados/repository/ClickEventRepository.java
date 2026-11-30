package br.com.mineirinho.achados.repository;

import br.com.mineirinho.achados.domain.ClickEvent;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;

public interface ClickEventRepository extends JpaRepository<ClickEvent, Long> {

    long countByClickedAtGreaterThanEqual(OffsetDateTime since);

    @Query("""
            SELECT c.source AS source, COUNT(c) AS total
            FROM ClickEvent c
            WHERE c.clickedAt >= :since
            GROUP BY c.source
            ORDER BY COUNT(c) DESC
            """)
    List<SourceClickProjection> countClicksBySourceSince(@Param("since") OffsetDateTime since);

    interface SourceClickProjection {
        String getSource();

        long getTotal();
    }
}
