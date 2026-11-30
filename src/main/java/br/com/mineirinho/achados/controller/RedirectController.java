package br.com.mineirinho.achados.controller;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.dto.OfferRedirectTarget;
import br.com.mineirinho.achados.service.AnalyticsService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.net.URI;

@RestController
public class RedirectController {

    private final AnalyticsService analyticsService;
    private final AppProperties properties;

    public RedirectController(AnalyticsService analyticsService, AppProperties properties) {
        this.analyticsService = analyticsService;
        this.properties = properties;
    }

    @GetMapping("/ir/{slug}")
    public ResponseEntity<Void> redirectToAffiliate(
            @PathVariable String slug,
            @RequestParam(name = "src", defaultValue = "direct") String source,
            @RequestHeader(name = HttpHeaders.USER_AGENT, required = false, defaultValue = "") String userAgent,
            HttpServletRequest request) {

        OfferRedirectTarget target = analyticsService.resolveRedirectTarget(slug);
        if (target == null) {
            return ResponseEntity.status(HttpStatus.FOUND)
                    .cacheControl(CacheControl.noStore())
                    .location(URI.create(properties.normalizedBaseUrl() + "/"))
                    .build();
        }

        String clientIp = resolveClientIp(request);
        analyticsService.recordClickAsync(target.offerId(), source, clientIp, userAgent);

        return ResponseEntity.status(HttpStatus.FOUND)
                .cacheControl(CacheControl.noStore())
                .location(URI.create(target.affiliateUrl()))
                .build();
    }

    private String resolveClientIp(HttpServletRequest request) {
        String forwardedFor = request.getHeader("X-Forwarded-For");
        if (forwardedFor != null && !forwardedFor.isBlank()) {
            return forwardedFor.split(",")[0].trim();
        }
        String realIp = request.getHeader("X-Real-IP");
        if (realIp != null && !realIp.isBlank()) {
            return realIp.trim();
        }
        return request.getRemoteAddr();
    }
}
