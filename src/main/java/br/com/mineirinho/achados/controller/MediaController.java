package br.com.mineirinho.achados.controller;

import br.com.mineirinho.achados.domain.MediaAsset;
import br.com.mineirinho.achados.service.MediaAssetService;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.concurrent.TimeUnit;

@RestController
public class MediaController {

    private final MediaAssetService mediaAssetService;

    public MediaController(MediaAssetService mediaAssetService) {
        this.mediaAssetService = mediaAssetService;
    }

    @GetMapping("/media/{id}")
    public ResponseEntity<byte[]> getMedia(@PathVariable String id) {
        return mediaAssetService.findById(id)
                .map(asset -> ResponseEntity.ok()
                        .contentType(parseMediaType(asset.getContentType()))
                        .cacheControl(CacheControl.maxAge(365, TimeUnit.DAYS).cachePublic())
                        .body(asset.getData()))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    private static MediaType parseMediaType(String contentType) {
        try {
            return MediaType.parseMediaType(contentType);
        } catch (Exception ex) {
            return MediaType.IMAGE_JPEG;
        }
    }
}
