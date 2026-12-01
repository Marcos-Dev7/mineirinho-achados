package br.com.mineirinho.achados.repository;

import br.com.mineirinho.achados.domain.MediaAsset;
import org.springframework.data.jpa.repository.JpaRepository;

public interface MediaAssetRepository extends JpaRepository<MediaAsset, String> {
}
