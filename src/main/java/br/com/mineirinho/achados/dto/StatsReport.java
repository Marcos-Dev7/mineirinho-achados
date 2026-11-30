package br.com.mineirinho.achados.dto;

import java.util.Map;

public record StatsReport(
        PeriodStats last24Hours,
        PeriodStats last7Days
) {
    public record PeriodStats(
            long offersFound,
            long offersPublished,
            long totalClicks,
            Map<String, Long> clicksBySource
    ) {
    }
}
