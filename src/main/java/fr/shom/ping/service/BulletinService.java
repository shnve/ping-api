package fr.shom.ping.service;

import com.querydsl.core.BooleanBuilder;
import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.model.GeneralArea;
import fr.shom.ping.model.QWarning;
import fr.shom.ping.model.Serie;
import fr.shom.ping.model.Warning;
import fr.shom.ping.model.WarningLocalityNames;
import fr.shom.ping.model.WarningReference;
import fr.shom.ping.model.dto.BulletinItemSummaryDto;
import fr.shom.ping.model.dto.BulletinPeriodDto;
import fr.shom.ping.model.dto.BulletinPeriodsSummaryDto;
import fr.shom.ping.model.dto.GeneralAreaDto;
import fr.shom.ping.model.dto.WarningLocalityNamesDto;
import fr.shom.ping.model.enums.WarningStatus;
import fr.shom.ping.repository.SerieRepository;
import fr.shom.ping.repository.WarningRepository;
import fr.shom.ping.utils.S124v2Util;
import fr.shom.ping.utils.WarningUtil;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// PISAC: servicio publico de solo lectura para Boletines Mensuales y Anuales (PUBLISHED + CANCELLED en UTC)
@Service
@RequiredArgsConstructor
public class BulletinService {

    public static final Set<WarningStatus> ALLOWED_BULLETIN_STATUSES = Set.of(
        WarningStatus.PUBLISHED,
        WarningStatus.CANCELLED
    );

    private static final int MIN_VALID_YEAR = 1990;
    private static final int MAX_VALID_YEAR = 2100;
    private static final int MAX_PAGE_SIZE = 100;

    private final EntityManager entityManager;
    private final WarningRepository warningRepository;
    private final SerieRepository serieRepository;

    public record UtcPeriodRange(Instant startInclusive, Instant endExclusive) {
    }

    public record BulletinDatasetSnapshot(
        int year,
        Integer month,
        Serie filteredSerie,
        List<Warning> warnings,
        long totalCount,
        long inForceCount,
        long cancelledCount,
        long maxLastUpdateEpochMs
    ) {
    }

    public static UtcPeriodRange computeUtcPeriodRange(int year, Integer month) {
        if (year < MIN_VALID_YEAR || year > MAX_VALID_YEAR) {
            throw new BadRequestException("validation.bulletin.invalid-year");
        }
        if (month != null) {
            if (month < 1 || month > 12) {
                throw new BadRequestException("validation.bulletin.invalid-month");
            }
            final ZonedDateTime start = ZonedDateTime.of(year, month, 1, 0, 0, 0, 0, ZoneOffset.UTC);
            return new UtcPeriodRange(start.toInstant(), start.plusMonths(1).toInstant());
        }
        final ZonedDateTime start = ZonedDateTime.of(year, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC);
        return new UtcPeriodRange(start.toInstant(), start.plusYears(1).toInstant());
    }

    public static WarningStatus parseAndValidateOptionalStatus(String rawStatus) {
        if (rawStatus == null || rawStatus.isBlank()) {
            return null;
        }
        final WarningStatus parsed;
        try {
            parsed = WarningStatus.valueOf(rawStatus.trim().toUpperCase());
        } catch (IllegalArgumentException ex) {
            throw new BadRequestException("error.api.warning-current-status-invalid");
        }
        if (!ALLOWED_BULLETIN_STATUSES.contains(parsed)) {
            throw new BadRequestException("error.api.warning-current-status-invalid");
        }
        return parsed;
    }

    @Transactional(readOnly = true)
    public BulletinPeriodsSummaryDto getAvailablePeriods(UUID serieId) {
        final StringBuilder sql = new StringBuilder(
            "SELECT "
                + "CAST(EXTRACT(YEAR FROM (w.publication_time AT TIME ZONE 'UTC')) AS INTEGER) AS pub_year, "
                + "CAST(EXTRACT(MONTH FROM (w.publication_time AT TIME ZONE 'UTC')) AS INTEGER) AS pub_month, "
                + "COUNT(*) AS total_count, "
                + "SUM(CASE WHEN w.status = 'PUBLISHED' THEN 1 ELSE 0 END) AS in_force_count, "
                + "SUM(CASE WHEN w.status = 'CANCELLED' THEN 1 ELSE 0 END) AS cancelled_count "
                + "FROM warning w "
                + "WHERE w.status IN ('PUBLISHED', 'CANCELLED') "
                + "AND w.publication_time IS NOT NULL "
        );
        if (serieId != null) {
            sql.append("AND w.serie_id = :serieId ");
        }
        sql.append("GROUP BY pub_year, pub_month ORDER BY pub_year DESC, pub_month DESC");

        final Query query = entityManager.createNativeQuery(sql.toString());
        if (serieId != null) {
            query.setParameter("serieId", serieId);
        }

        @SuppressWarnings("unchecked")
        final List<Object[]> rows = query.getResultList();
        final List<BulletinPeriodDto> monthly = new ArrayList<>(rows.size());
        final Map<Integer, long[]> annualTotals = new LinkedHashMap<>();

        for (Object[] row : rows) {
            if (row == null || row.length < 5 || row[0] == null || row[1] == null) {
                continue;
            }
            final int y = ((Number) row[0]).intValue();
            final int m = ((Number) row[1]).intValue();
            final long total = row[2] != null ? ((Number) row[2]).longValue() : 0L;
            final long inForce = row[3] != null ? ((Number) row[3]).longValue() : 0L;
            final long cancelled = row[4] != null ? ((Number) row[4]).longValue() : 0L;

            monthly.add(BulletinPeriodDto.builder()
                .year(y)
                .month(m)
                .totalCount(total)
                .inForceCount(inForce)
                .cancelledCount(cancelled)
                .build());

            final long[] acc = annualTotals.computeIfAbsent(y, k -> new long[3]);
            acc[0] += total;
            acc[1] += inForce;
            acc[2] += cancelled;
        }

        final List<BulletinPeriodDto> annual = new ArrayList<>(annualTotals.size());
        for (Map.Entry<Integer, long[]> entry : annualTotals.entrySet()) {
            final long[] acc = entry.getValue();
            annual.add(BulletinPeriodDto.builder()
                .year(entry.getKey())
                .totalCount(acc[0])
                .inForceCount(acc[1])
                .cancelledCount(acc[2])
                .build());
        }

        return BulletinPeriodsSummaryDto.builder()
            .monthly(monthly)
            .annual(annual)
            .build();
    }

    @Transactional(readOnly = true)
    public Page<BulletinItemSummaryDto> getBulletinItems(
        int year,
        Integer month,
        UUID serieId,
        String rawStatus,
        Pageable pageable
    ) {
        final UtcPeriodRange range = computeUtcPeriodRange(year, month);
        final WarningStatus statusFilter = parseAndValidateOptionalStatus(rawStatus);
        final BooleanBuilder predicate = buildBulletinPredicate(range, serieId, statusFilter);

        final int pageNumber = pageable != null ? Math.max(0, pageable.getPageNumber()) : 0;
        final int requestedSize = pageable != null ? pageable.getPageSize() : 20;
        final int safeSize = Math.min(MAX_PAGE_SIZE, Math.max(1, requestedSize));
        final Sort sort = Sort.by(
            Sort.Order.desc("publicationTime"),
            Sort.Order.desc("year"),
            Sort.Order.desc("warningNumber"),
            Sort.Order.asc("id")
        );

        return warningRepository.findAll(predicate, PageRequest.of(pageNumber, safeSize, sort))
            .map(BulletinService::toItemSummaryDto);
    }

    @Transactional(readOnly = true)
    public BulletinDatasetSnapshot loadDatasetForPdf(int year, Integer month, UUID serieId) {
        final UtcPeriodRange range = computeUtcPeriodRange(year, month);
        final Serie filteredSerie = serieId != null ? serieRepository.findById(serieId).orElse(null) : null;
        final BooleanBuilder predicate = buildBulletinPredicate(range, serieId, null);
        final Sort sort = Sort.by(
            Sort.Order.desc("publicationTime"),
            Sort.Order.desc("year"),
            Sort.Order.desc("warningNumber"),
            Sort.Order.asc("id")
        );

        final Iterable<Warning> iterable = warningRepository.findAll(predicate, sort);
        final List<Warning> warnings = new ArrayList<>();
        long inForce = 0L;
        long cancelled = 0L;
        long maxEpochMs = 0L;

        for (Warning w : iterable) {
            if (w == null || !ALLOWED_BULLETIN_STATUSES.contains(w.getStatus())) {
                continue;
            }
            // Inicializar asociaciones perezosas requeridas por el renderizador PDF antes de liberar la sesion JPA
            initializeForPdfRendering(w);
            warnings.add(w);
            if (w.getStatus() == WarningStatus.CANCELLED) {
                cancelled++;
            } else {
                inForce++;
            }
            maxEpochMs = Math.max(maxEpochMs, extractEffectiveLastModifiedEpochMs(w));
        }

        return new BulletinDatasetSnapshot(
            year,
            month,
            filteredSerie,
            warnings,
            warnings.size(),
            inForce,
            cancelled,
            maxEpochMs
        );
    }

    private static BooleanBuilder buildBulletinPredicate(
        UtcPeriodRange range,
        UUID serieId,
        WarningStatus statusFilter
    ) {
        final QWarning w = QWarning.warning;
        final BooleanBuilder builder = new BooleanBuilder();
        builder.and(w.publicationTime.isNotNull());
        builder.and(w.publicationTime.goe(range.startInclusive()));
        builder.and(w.publicationTime.lt(range.endExclusive()));
        if (statusFilter != null) {
            builder.and(w.status.eq(statusFilter));
        } else {
            builder.and(w.status.in(ALLOWED_BULLETIN_STATUSES));
        }
        if (serieId != null) {
            builder.and(w.serie.id.eq(serieId));
        }
        return builder;
    }

    private static void initializeForPdfRendering(Warning warning) {
        if (warning.getSerie() != null) {
            warning.getSerie().getName();
            warning.getSerie().getInternationalName();
        }
        if (warning.getWarningReferences() != null) {
            for (WarningReference ref : warning.getWarningReferences()) {
                if (ref != null && ref.getWarnings() != null) {
                    for (Warning target : ref.getWarnings()) {
                        if (target != null && target.getSerie() != null) {
                            target.getSerie().getName();
                            target.getSerie().getInternationalName();
                        }
                    }
                }
            }
        }
    }

    private static long extractEffectiveLastModifiedEpochMs(Warning warning) {
        long max = 0L;
        if (warning.getLastUpdate() != null) {
            max = Math.max(max, warning.getLastUpdate().toEpochMilli());
        }
        if (warning.getCancellationDate() != null) {
            max = Math.max(max, warning.getCancellationDate().toEpochMilli());
        }
        if (warning.getPublicationTime() != null) {
            max = Math.max(max, warning.getPublicationTime().toEpochMilli());
        }
        if (warning.getCreationDate() != null) {
            max = Math.max(max, warning.getCreationDate().toEpochMilli());
        }
        return max;
    }

    static BulletinItemSummaryDto toItemSummaryDto(Warning warning) {
        final Serie serie = warning.getSerie();
        final SortedSet<GeneralAreaDto> areaDtos = new TreeSet<>();
        if (warning.getGeneralAreas() != null) {
            for (GeneralArea ga : warning.getGeneralAreas()) {
                if (ga == null || ga.getSubArea() == null) {
                    continue;
                }
                areaDtos.add(GeneralAreaDto.builder()
                    .id(ga.getId())
                    .subAreaId(ga.getSubArea().getId())
                    .position(ga.getPosition())
                    .locationNames(WarningUtil.convertGeneralAreaInformationToLocationNames(
                        ga.getName(), ga.getInternationalName()))
                    .build());
            }
        }

        final List<WarningLocalityNamesDto> localityDtos = new ArrayList<>();
        for (WarningLocalityNames loc : S124v2Util.getLocalitiesOrderedByGeneralAreas(warning).toList()) {
            if (loc == null || loc.getParent() == null) {
                continue;
            }
            localityDtos.add(WarningLocalityNamesDto.builder()
                .id(loc.getId())
                .position(loc.getPosition())
                .name(loc.getName())
                .internationalName(loc.getInternationalName())
                .parentId(loc.getParent().getId())
                .build());
        }

        return BulletinItemSummaryDto.builder()
            .id(warning.getId())
            .serieId(serie != null ? serie.getId() : null)
            .nameOfSeries(warning.getNameOfSeries())
            .internationalSerieName(serie != null ? serie.getInternationalName() : null)
            .serieType(serie != null ? serie.getType() : null)
            .globalWarningType(serie != null && serie.getType() != null ? serie.getType().getGlobalWarningType() : null)
            .warningNumber(warning.getWarningNumber())
            .year(warning.getYear())
            .status(warning.getStatus())
            .publicationTime(warning.getPublicationTime())
            .cancellationDate(warning.getCancellationDate())
            .warningHazardTypeGeneral(warning.getWarningHazardTypeGeneral())
            .generalAreas(WarningUtil.convertGeneralAreaDtoSortedSetToMap(areaDtos))
            .localities(WarningUtil.convertLocalityDtoSortedSetToMap(localityDtos, areaDtos))
            .build();
    }
}
