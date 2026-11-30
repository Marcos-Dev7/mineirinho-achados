package br.com.mineirinho.achados.service;

import br.com.mineirinho.achados.config.AppProperties;
import br.com.mineirinho.achados.domain.MonitoredTarget;
import br.com.mineirinho.achados.repository.MonitoredTargetRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

@Service
public class MonitoredTargetService {

    private static final Logger log = LoggerFactory.getLogger(MonitoredTargetService.class);

    private final MonitoredTargetRepository targetRepository;
    private final AppProperties properties;

    public MonitoredTargetService(MonitoredTargetRepository targetRepository, AppProperties properties) {
        this.targetRepository = targetRepository;
        this.properties = properties;
    }

    @Transactional(readOnly = true)
    public List<MonitoredTarget> listActiveTargets() {
        return targetRepository.findByActiveTrueOrderByIdAsc();
    }

    @Transactional
    public MonitoredTarget addOrReactivateTarget(String rawTerm, BigDecimal minDiscount) {
        if (rawTerm == null || rawTerm.isBlank()) {
            throw new IllegalArgumentException("Informe um termo válido para monitoramento.");
        }
        String normalizedTerm = rawTerm.trim().replaceAll("\\s{2,}", " ").toLowerCase(Locale.ROOT);
        BigDecimal effectiveDiscount = minDiscount != null
                ? minDiscount
                : properties.radar().defaultMinDiscount();

        Optional<MonitoredTarget> existing = targetRepository.findByTermIgnoreCase(normalizedTerm);
        if (existing.isPresent()) {
            MonitoredTarget target = existing.get();
            target.setActive(true);
            target.setMinDiscount(effectiveDiscount);
            MonitoredTarget saved = targetRepository.save(target);
            log.info("Alvo reativado/atualizado: id={}, term='{}', minDiscount={}%",
                    saved.getId(), saved.getTerm(), saved.getMinDiscount());
            return saved;
        }

        MonitoredTarget created = new MonitoredTarget(normalizedTerm, effectiveDiscount);
        MonitoredTarget saved = targetRepository.save(created);
        log.info("Novo alvo cadastrado: id={}, term='{}', minDiscount={}%",
                saved.getId(), saved.getTerm(), saved.getMinDiscount());
        return saved;
    }

    @Transactional
    public Optional<MonitoredTarget> deactivateTarget(Long id) {
        if (id == null) {
            return Optional.empty();
        }
        return targetRepository.findById(id).map(target -> {
            target.setActive(false);
            MonitoredTarget saved = targetRepository.save(target);
            log.info("Alvo desativado: id={}, term='{}'", saved.getId(), saved.getTerm());
            return saved;
        });
    }
}
