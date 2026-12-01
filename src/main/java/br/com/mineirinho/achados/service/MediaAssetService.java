package br.com.mineirinho.achados.service;

import br.com.mineirinho.achados.domain.MediaAsset;
import br.com.mineirinho.achados.repository.MediaAssetRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.UUID;

@Service
public class MediaAssetService {

    private final MediaAssetRepository mediaAssetRepository;

    public MediaAssetService(MediaAssetRepository mediaAssetRepository) {
        this.mediaAssetRepository = mediaAssetRepository;
    }

    @Transactional
    public String saveMedia(byte[] data, String contentType) {
        if (data == null || data.length == 0) {
            throw new IllegalArgumentException("Imagem vazia.");
        }
        String normalizedType = (contentType == null || contentType.isBlank()) ? "image/jpeg" : contentType.trim();
        String id = UUID.randomUUID().toString().replace("-", "");
        mediaAssetRepository.save(new MediaAsset(id, normalizedType, data));
        return "/media/" + id;
    }

    @Transactional(readOnly = true)
    public Optional<MediaAsset> findByImageUrl(String imageUrl) {
        if (imageUrl == null || !imageUrl.startsWith("/media/")) {
            return Optional.empty();
        }
        String id = imageUrl.substring("/media/".length()).trim();
        if (id.isEmpty()) {
            return Optional.empty();
        }
        return mediaAssetRepository.findById(id);
    }

    @Transactional(readOnly = true)
    public Optional<MediaAsset> findById(String id) {
        if (id == null || id.isBlank()) {
            return Optional.empty();
        }
        return mediaAssetRepository.findById(id.trim());
    }
}
