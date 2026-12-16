package fr.shom.ping.service;

import fr.shom.ping.model.FeaturePart;
import fr.shom.ping.model.GeneralArea;
import fr.shom.ping.model.Serie;
import fr.shom.ping.model.Warning;
import fr.shom.ping.model.WarningLocalityNames;
import fr.shom.ping.model.WarningReference;
import fr.shom.ping.model.enums.WarningStatus;
import fr.shom.ping.repository.WarningRepository;
import fr.shom.ping.utils.S124DownloadUtil;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// PISAC (spec-005 §4.3): lectura e hidratacion micro-transaccional por aviso para operar fuera de transacciones largas (statement_timeout=30000)
@Service
@RequiredArgsConstructor
public class S124WarningHydratorService {

    private final WarningRepository warningRepository;

    public enum CandidateDisposition {
        ELIGIBLE,
        SKIPPED_NON_S124,
        NOT_PUBLISHED
    }

    public record HydratedWarningCandidate(
        CandidateDisposition disposition,
        Warning warning
    ) {
        public static HydratedWarningCandidate eligible(Warning warning) {
            return new HydratedWarningCandidate(CandidateDisposition.ELIGIBLE, warning);
        }

        public static HydratedWarningCandidate skippedNonS124() {
            return new HydratedWarningCandidate(CandidateDisposition.SKIPPED_NON_S124, null);
        }

        public static HydratedWarningCandidate notPublished() {
            return new HydratedWarningCandidate(CandidateDisposition.NOT_PUBLISHED, null);
        }
    }

    @Transactional(readOnly = true)
    public List<UUID> findPublishedWarningSnapshotIds() {
        return warningRepository.findIdsByStatusOrderByPublicationTimeDesc(WarningStatus.PUBLISHED);
    }

    @Transactional(readOnly = true)
    public HydratedWarningCandidate loadHydratedS124WarningIfEligible(UUID warningId) {
        final Optional<Warning> found = warningRepository.findById(warningId);
        if (found.isEmpty()) {
            return HydratedWarningCandidate.notPublished();
        }
        final Warning warning = found.get();
        if (warning.getStatus() != WarningStatus.PUBLISHED) {
            return HydratedWarningCandidate.notPublished();
        }
        if (!isS124ResignEligible(warning)) {
            return HydratedWarningCandidate.skippedNonS124();
        }

        hydrateForS124Generation(warning);
        return HydratedWarningCandidate.eligible(warning);
    }

    public static boolean isS124ResignEligible(Warning warning) {
        if (!S124DownloadUtil.isS124Producible(warning)) {
            return false;
        }
        if (StringUtils.isBlank(warning.getMaritimeServiceihoProducerCode())) {
            return false;
        }
        final Serie serie = warning.getSerie();
        return serie.getMandatoryLanguages() != null && !serie.getMandatoryLanguages().isEmpty();
    }

    private static void hydrateForS124Generation(Warning warning) {
        initializeSerie(warning.getSerie());
        if (warning.getTitles() != null) {
            warning.getTitles().size();
        }
        if (warning.getApprovedBy() != null) {
            warning.getApprovedBy().getEmail();
        }
        if (warning.getLastUpdateUser() != null) {
            warning.getLastUpdateUser().getEmail();
        }
        if (warning.getGeneralAreas() != null) {
            for (GeneralArea area : warning.getGeneralAreas()) {
                if (area.getSubArea() != null) {
                    area.getSubArea().getId();
                }
            }
        }
        if (warning.getLocalities() != null) {
            for (WarningLocalityNames locality : warning.getLocalities()) {
                if (locality.getParent() != null) {
                    locality.getParent().getId();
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
            for (WarningReference reference : warning.getWarningReferences()) {
                if (reference.getWarnings() != null) {
                    for (Warning referencedWarning : reference.getWarnings()) {
                        referencedWarning.getWarningNumber();
                        referencedWarning.getYear();
                        initializeSerie(referencedWarning.getSerie());
                    }
                }
            }
        }
    }

    private static void initializeSerie(Serie serie) {
        if (serie == null) {
            return;
        }
        serie.getName();
        serie.getInternationalName();
        if (serie.getMandatoryLanguages() != null) {
            serie.getMandatoryLanguages().size();
        }
        if (serie.getOptionalLanguages() != null) {
            serie.getOptionalLanguages().size();
        }
        if (serie.getMaritimeService() != null) {
            serie.getMaritimeService().getIhoProducerCode();
            serie.getMaritimeService().isS124DataProducer();
        }
    }
}
