package fr.shom.ping.service;

import fr.shom.ping.model.DistributionRecipient;
import fr.shom.ping.model.FeaturePart;
import fr.shom.ping.model.GeneralArea;
import fr.shom.ping.model.Serie;
import fr.shom.ping.model.Warning;
import fr.shom.ping.model.WarningLocalityNames;
import fr.shom.ping.model.WarningReference;
import fr.shom.ping.repository.DistributionRecipientRepository;
import fr.shom.ping.repository.WarningRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// PISAC (spec-009 §5.1): lectura corta e hidratacion fuera de transaccion larga para despacho de correo post-commit
@Service
@RequiredArgsConstructor
public class WarningDistributionHydratorService {

    private final WarningRepository warningRepository;
    private final DistributionRecipientRepository recipientRepository;

    public record DistributionSnapshot(
        Warning warning,
        List<DistributionRecipient> recipients
    ) {}

    @Transactional(readOnly = true)
    public Optional<DistributionSnapshot> loadSnapshot(UUID warningId) {
        if (warningId == null) {
            return Optional.empty();
        }
        final Optional<Warning> found = warningRepository.findById(warningId);
        if (found.isEmpty()) {
            return Optional.empty();
        }
        final Warning warning = found.get();
        final Serie serie = warning.getSerie();
        if (serie == null || serie.getId() == null) {
            return Optional.empty();
        }

        final List<DistributionRecipient> activeRecipients = recipientRepository.findActiveBySerieId(serie.getId());
        if (activeRecipients.isEmpty()) {
            return Optional.empty();
        }

        hydrateWarningGraph(warning);
        return Optional.of(new DistributionSnapshot(warning, List.copyOf(activeRecipients)));
    }

    private static void hydrateWarningGraph(Warning warning) {
        final Serie serie = warning.getSerie();
        if (serie != null) {
            if (serie.getMaritimeService() != null) {
                serie.getMaritimeService().getName();
                serie.getMaritimeService().getIhoProducerCode();
            }
            if (serie.getMandatoryLanguages() != null) {
                serie.getMandatoryLanguages().size();
            }
            if (serie.getOptionalLanguages() != null) {
                serie.getOptionalLanguages().size();
            }
        }
        if (warning.getGeneralAreas() != null) {
            for (GeneralArea area : warning.getGeneralAreas()) {
                if (area.getSubArea() != null) {
                    area.getSubArea().getId();
                }
            }
        }
        if (warning.getLocalities() != null) {
            for (WarningLocalityNames loc : warning.getLocalities()) {
                if (loc.getParent() != null) {
                    loc.getParent().getId();
                }
            }
        }
        if (warning.getFeatureParts() != null) {
            for (FeaturePart part : warning.getFeatureParts()) {
                if (part.getInformation() != null) {
                    part.getInformation().size();
                }
                if (part.getGeometries() != null) {
                    part.getGeometries().size();
                }
                if (part.getAffectedAreas() != null) {
                    part.getAffectedAreas().size();
                }
                if (part.getFixedDateRanges() != null) {
                    part.getFixedDateRanges().size();
                }
                if (part.getWarningHazardTypeDetails() != null) {
                    part.getWarningHazardTypeDetails().size();
                }
            }
        }
        if (warning.getWarningReferences() != null) {
            for (WarningReference ref : warning.getWarningReferences()) {
                if (ref.getWarnings() != null) {
                    for (Warning linked : ref.getWarnings()) {
                        if (linked.getSerie() != null) {
                            linked.getSerie().getInternationalName();
                        }
                    }
                }
            }
        }
    }
}
