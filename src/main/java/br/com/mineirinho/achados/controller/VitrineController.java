package br.com.mineirinho.achados.controller;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.dto.OfferCardView;
import br.com.mineirinho.achados.service.VitrineService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;

import java.util.List;

@Controller
public class VitrineController {

    private final VitrineService vitrineService;
    private final AppProperties properties;

    public VitrineController(VitrineService vitrineService, AppProperties properties) {
        this.vitrineService = vitrineService;
        this.properties = properties;
    }

    @GetMapping("/")
    public String vitrine(@RequestParam(name = "q", required = false) String query, Model model) {
        List<OfferCardView> offers = vitrineService.listPublishedOffers(query);

        long fullOffersCount = offers.stream().filter(OfferCardView::full).count();
        int maxDiscountPercent = offers.stream().mapToInt(OfferCardView::discountRounded).max().orElse(0);

        model.addAttribute("siteName", properties.siteName());
        model.addAttribute("whatsappGroupUrl", blankToNull(properties.whatsappGroupUrl()));
        model.addAttribute("telegramChannelUrl", blankToNull(properties.telegramChannelUrl()));
        model.addAttribute("query", query != null ? query.trim() : "");
        model.addAttribute("offers", offers);
        model.addAttribute("totalOffers", offers.size());
        model.addAttribute("fullOffersCount", fullOffersCount);
        model.addAttribute("maxDiscountPercent", maxDiscountPercent);

        return "vitrine";
    }

    private static String blankToNull(String value) {
        return (value == null || value.isBlank()) ? null : value.trim();
    }
}
