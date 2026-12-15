package fr.shom.ping.utils;

import fr.shom.ping.exception.BadRequestException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PISAC (spec-004 V11-08): parseador estricto en UTC para los filtros temporales SECOM v1 (validFrom / validTo).
 * Soporta formato básico IEC 63173-2 / SECOMLib (yyyyMMddTHHmmss[Z|±HHmm]) y extendido RFC 3339 / ISO-8601.
 */
public final class SecomTemporalFilterParser {

    private static final int MAX_DATETIME_LENGTH = 64;

    private static final Pattern BASIC_ISO_PATTERN =
        Pattern.compile("^(\\d{8}[Tt]\\d{6})(?:([Zz])|([+-]\\d{2}:?\\d{2}))?$");

    private static final Pattern EXTENDED_ISO_PATTERN =
        Pattern.compile("^(\\d{4}-\\d{2}-\\d{2}[Tt]\\d{2}:\\d{2}:\\d{2}(?:\\.\\d{1,9})?)(?:([Zz])|([+-]\\d{2}:?\\d{2}))?$");

    private static final DateTimeFormatter BASIC_LOCAL_STRICT = new DateTimeFormatterBuilder()
        .parseCaseInsensitive()
        .appendPattern("uuuuMMdd'T'HHmmss")
        .toFormatter()
        .withResolverStyle(ResolverStyle.STRICT);

    private static final DateTimeFormatter EXTENDED_LOCAL_STRICT = new DateTimeFormatterBuilder()
        .parseCaseInsensitive()
        .appendPattern("uuuu-MM-dd'T'HH:mm:ss")
        .optionalStart()
        .appendFraction(ChronoField.NANO_OF_SECOND, 1, 9, true)
        .optionalEnd()
        .toFormatter()
        .withResolverStyle(ResolverStyle.STRICT);

    private SecomTemporalFilterParser() {
    }

    public static Instant parseIso8601Utc(String paramName, String rawValue) {
        if (rawValue == null || rawValue.isEmpty()) {
            return null;
        }
        if (rawValue.trim().isEmpty()) {
            throw new BadRequestException("Wrong parameter value: " + paramName + " must not be blank.");
        }
        final String trimmed = rawValue.trim();
        if (trimmed.length() > MAX_DATETIME_LENGTH) {
            throw new BadRequestException(
                "Wrong parameter value: " + paramName + " must be a valid ISO-8601 UTC date-time."
            );
        }

        final Matcher basicMatcher = BASIC_ISO_PATTERN.matcher(trimmed);
        if (basicMatcher.matches()) {
            return toUtcInstant(paramName, basicMatcher.group(1), basicMatcher.group(2), basicMatcher.group(3), BASIC_LOCAL_STRICT);
        }

        final Matcher extendedMatcher = EXTENDED_ISO_PATTERN.matcher(trimmed);
        if (extendedMatcher.matches()) {
            return toUtcInstant(paramName, extendedMatcher.group(1), extendedMatcher.group(2), extendedMatcher.group(3), EXTENDED_LOCAL_STRICT);
        }

        throw new BadRequestException(
            "Wrong parameter value: " + paramName + " must be a valid ISO-8601 UTC date-time."
        );
    }

    public static void validateRange(Instant validFrom, Instant validTo) {
        if (validFrom != null && validTo != null && validFrom.isAfter(validTo)) {
            throw new BadRequestException(
                "Wrong parameter value: validFrom must be less than or equal to validTo."
            );
        }
    }

    private static Instant toUtcInstant(
        String paramName,
        String localPart,
        String zuluPart,
        String offsetPart,
        DateTimeFormatter formatter
    ) {
        try {
            final LocalDateTime localDateTime = LocalDateTime.parse(localPart, formatter);
            if (zuluPart != null || offsetPart == null) {
                return localDateTime.toInstant(ZoneOffset.UTC);
            }
            final ZoneOffset offset = ZoneOffset.of(offsetPart);
            return OffsetDateTime.of(localDateTime, offset).toInstant();
        } catch (DateTimeException e) {
            throw new BadRequestException(
                "Wrong parameter value: " + paramName + " must be a valid ISO-8601 UTC date-time."
            );
        }
    }
}
