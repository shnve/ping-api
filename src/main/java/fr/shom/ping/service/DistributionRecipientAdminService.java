package fr.shom.ping.service;

import fr.shom.ping.exception.BadRequestException;
import fr.shom.ping.exception.DuplicateDistributionRecipientException;
import fr.shom.ping.exception.NotFoundException;
import fr.shom.ping.model.DistributionRecipient;
import fr.shom.ping.model.Serie;
import fr.shom.ping.model.dto.DistributionRecipientDto;
import fr.shom.ping.model.dto.DistributionRecipientUpsertDto;
import fr.shom.ping.model.dto.DistributionSerieOptionDto;
import fr.shom.ping.model.dto.PageResponseDto;
import fr.shom.ping.model.enums.DistributionDeliveryFormat;
import fr.shom.ping.repository.DistributionRecipientRepository;
import fr.shom.ping.repository.SerieRepository;
import fr.shom.ping.utils.SerieS124Eligibility;
import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.apache.commons.lang3.StringUtils;
import org.apache.commons.validator.routines.EmailValidator;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

// PISAC (spec-009 §4): servicio administrativo CRUD y validaciones de negocio de destinatarios de distribucion
@Service
@RequiredArgsConstructor
public class DistributionRecipientAdminService {

    public static final String CODE_INVALID_FILTER = "distribution.recipient.invalid-filter";
    public static final String CODE_NAME_REQUIRED = "distribution.recipient.name-required";
    public static final String CODE_INVALID_EMAIL = "distribution.recipient.email-invalid";
    public static final String CODE_FORMAT_REQUIRED = "distribution.recipient.format-required";
    public static final String CODE_SERIES_REQUIRED = "distribution.recipient.series-required";
    public static final String CODE_SERIE_NOT_FOUND = "distribution.recipient.serie-not-found";
    public static final String CODE_S124_UNSUPPORTED_SERIES = "distribution.recipient.s124-unsupported-series";
    public static final String CODE_RECIPIENT_NOT_FOUND = "distribution.recipient.not-found";

    private static final int MAX_PAGE_SIZE = 100;

    private final DistributionRecipientRepository recipientRepository;
    private final SerieRepository serieRepository;

    @Transactional(readOnly = true)
    public PageResponseDto<DistributionRecipientDto> search(
        String search,
        Boolean active,
        DistributionDeliveryFormat deliveryFormat,
        int page,
        int size
    ) {
        if (page < 0 || size < 1 || size > MAX_PAGE_SIZE) {
            throw new BadRequestException(CODE_INVALID_FILTER);
        }
        final String trimmedSearch = StringUtils.trimToNull(search);
        if (trimmedSearch != null && trimmedSearch.length() > 120) {
            throw new BadRequestException(CODE_INVALID_FILTER);
        }
        final String searchPattern = trimmedSearch == null
            ? null
            : "%" + escapeLikeWildcards(trimmedSearch.toLowerCase(Locale.ROOT)) + "%";

        final Page<DistributionRecipientDto> mappedPage = recipientRepository
            .findFiltered(searchPattern, active, deliveryFormat, PageRequest.of(page, size))
            .map(DistributionRecipientDto::fromEntity);
        return PageResponseDto.from(mappedPage);
    }

    @Transactional(readOnly = true)
    public List<DistributionSerieOptionDto> listEligibleSeriesOptions() {
        return serieRepository.findAll().stream()
            .sorted(Comparator.comparing(s -> s.getName() != null ? s.getName() : "", String.CASE_INSENSITIVE_ORDER))
            .map(DistributionSerieOptionDto::fromSerie)
            .toList();
    }

    @Transactional(readOnly = true)
    public DistributionRecipientDto findById(UUID id) {
        final DistributionRecipient entity = recipientRepository.findById(id)
            .orElseThrow(() -> new NotFoundException(CODE_RECIPIENT_NOT_FOUND));
        return DistributionRecipientDto.fromEntity(entity);
    }

    @Transactional
    public DistributionRecipientDto create(DistributionRecipientUpsertDto dto, String actor) {
        final ValidatedUpsert validated = validateAndResolveUpsert(dto, null);
        final Instant nowUtc = Instant.now();
        final String normalizedActor = sanitizeActor(actor);

        final DistributionRecipient entity = DistributionRecipient.builder()
            .id(UUID.randomUUID())
            .name(validated.name())
            .email(validated.normalizedEmail())
            .deliveryFormat(validated.deliveryFormat())
            .active(validated.active())
            .series(validated.series())
            .createdAtUtc(nowUtc)
            .updatedAtUtc(nowUtc)
            .createdBy(normalizedActor)
            .updatedBy(normalizedActor)
            .build();

        return DistributionRecipientDto.fromEntity(recipientRepository.save(entity));
    }

    @Transactional
    public DistributionRecipientDto update(UUID id, DistributionRecipientUpsertDto dto, String actor) {
        final DistributionRecipient existing = recipientRepository.findById(id)
            .orElseThrow(() -> new NotFoundException(CODE_RECIPIENT_NOT_FOUND));

        final ValidatedUpsert validated = validateAndResolveUpsert(dto, id);
        existing.setName(validated.name());
        existing.setEmail(validated.normalizedEmail());
        existing.setDeliveryFormat(validated.deliveryFormat());
        existing.setActive(validated.active());
        existing.setSeries(validated.series());
        existing.setUpdatedAtUtc(Instant.now());
        existing.setUpdatedBy(sanitizeActor(actor));

        return DistributionRecipientDto.fromEntity(recipientRepository.save(existing));
    }

    @Transactional
    public DistributionRecipientDto updateActive(UUID id, boolean active, String actor) {
        final DistributionRecipient existing = recipientRepository.findById(id)
            .orElseThrow(() -> new NotFoundException(CODE_RECIPIENT_NOT_FOUND));
        existing.setActive(active);
        existing.setUpdatedAtUtc(Instant.now());
        existing.setUpdatedBy(sanitizeActor(actor));
        return DistributionRecipientDto.fromEntity(recipientRepository.save(existing));
    }

    @Transactional
    public void delete(UUID id) {
        final DistributionRecipient existing = recipientRepository.findById(id)
            .orElseThrow(() -> new NotFoundException(CODE_RECIPIENT_NOT_FOUND));
        recipientRepository.delete(existing);
    }

    private ValidatedUpsert validateAndResolveUpsert(DistributionRecipientUpsertDto dto, UUID existingId) {
        if (dto == null) {
            throw new BadRequestException(CODE_INVALID_FILTER);
        }

        final String cleanName = normalizeSingleLineText(dto.getName());
        if (StringUtils.isBlank(cleanName) || cleanName.length() > 200) {
            throw new BadRequestException(CODE_NAME_REQUIRED);
        }

        final String rawEmail = dto.getEmail();
        if (rawEmail == null || containsControlChars(rawEmail)) {
            throw new BadRequestException(CODE_INVALID_EMAIL);
        }
        final String normalizedEmail = rawEmail.trim().toLowerCase(Locale.ROOT);
        if (normalizedEmail.isEmpty() || normalizedEmail.length() > 255
            || !EmailValidator.getInstance().isValid(normalizedEmail)) {
            throw new BadRequestException(CODE_INVALID_EMAIL);
        }

        final DistributionDeliveryFormat format = dto.getDeliveryFormat();
        if (format == null) {
            throw new BadRequestException(CODE_FORMAT_REQUIRED);
        }

        final Set<UUID> requestedSerieIds = dto.getSerieIds();
        if (requestedSerieIds == null || requestedSerieIds.isEmpty()
            || requestedSerieIds.stream().anyMatch(Objects::isNull)) {
            throw new BadRequestException(CODE_SERIES_REQUIRED);
        }

        final boolean duplicatedEmail = existingId == null
            ? recipientRepository.existsByEmailIgnoreCase(normalizedEmail)
            : recipientRepository.existsByEmailIgnoreCaseAndIdNot(normalizedEmail, existingId);
        if (duplicatedEmail) {
            throw new DuplicateDistributionRecipientException();
        }

        final List<Serie> loadedSeries = serieRepository.findAllById(requestedSerieIds);
        if (loadedSeries.size() != requestedSerieIds.size()) {
            throw new NotFoundException(CODE_SERIE_NOT_FOUND);
        }

        if (format == DistributionDeliveryFormat.S124) {
            final boolean atLeastOneS124Capable = loadedSeries.stream().anyMatch(SerieS124Eligibility::isEnglishS124Capable);
            if (!atLeastOneS124Capable) {
                throw new BadRequestException(CODE_S124_UNSUPPORTED_SERIES);
            }
        }

        final boolean active = dto.getActive() == null || dto.getActive();
        return new ValidatedUpsert(cleanName, normalizedEmail, format, active, new LinkedHashSet<>(loadedSeries));
    }

    private static String normalizeSingleLineText(String input) {
        if (input == null) {
            return "";
        }
        if (containsControlChars(input)) {
            throw new BadRequestException(CODE_NAME_REQUIRED);
        }
        return StringUtils.normalizeSpace(input);
    }

    private static boolean containsControlChars(String text) {
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '\r' || c == '\n' || c == '\0') {
                return true;
            }
        }
        return false;
    }

    private static String sanitizeActor(String actor) {
        final String trimmed = StringUtils.trimToNull(actor);
        if (trimmed == null) {
            return "SYSTEM";
        }
        return StringUtils.left(trimmed, 255);
    }

    private static String escapeLikeWildcards(String input) {
        return input.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private record ValidatedUpsert(
        String name,
        String normalizedEmail,
        DistributionDeliveryFormat deliveryFormat,
        boolean active,
        Set<Serie> series
    ) {}
}
