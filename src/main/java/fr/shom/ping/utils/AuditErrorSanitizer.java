package fr.shom.ping.utils;

import java.util.regex.Pattern;
import org.apache.commons.lang3.StringUtils;

// PISAC (spec-005 V11-09): sanitizador defensivo para resumenes de error en s100_signature_audit_log y respuestas admin
public final class AuditErrorSanitizer {

    public static final int MAX_SUMMARY_LENGTH = 240;

    // Detecta rutas Windows (C:\...), URI file:..., rutas absolutas Unix (/DATA/..., /tmp/..., /home/..., /var/..., /etc/..., /opt/...)
    // y referencias directas a extensiones de almacenes criptograficos.
    private static final Pattern WINDOWS_PATH_PATTERN = Pattern.compile("(?i)\\b[a-z]:[\\\\/][^\\s,;\"'<>|]+");
    private static final Pattern FILE_URI_PATTERN = Pattern.compile("(?i)\\bfile:[^\\s,;\"'<>|]+");
    private static final Pattern UNIX_PATH_PATTERN = Pattern.compile("(?:/[A-Za-z0-9._\\-]+){2,}/?");
    private static final Pattern KEYSTORE_FILENAME_PATTERN = Pattern.compile("(?i)\\b[^\\s,;\"'<>|]*\\.(?:jks|p12|pfx|key|pem|csr)\\b");
    private static final Pattern SECRET_FRAGMENT_PATTERN = Pattern.compile(
        "(?i)\\b(password|passwd|pwd|secret|storepass|keypass|token)\\s*[:=]\\s*[^\\s,;\"']+"
    );
    private static final Pattern SQL_FRAGMENT_PATTERN = Pattern.compile(
        "(?is)\\b(select|insert|update|delete)\\b.+\\b(from|into|set)\\b[^;\\r\\n]*"
    );
    private static final Pattern WHITESPACE_PATTERN = Pattern.compile("[\\r\\n\\t]+|\\s{2,}");

    private AuditErrorSanitizer() {
    }

    public static String sanitize(Throwable throwable, String fallbackCode) {
        if (throwable == null) {
            return StringUtils.defaultIfBlank(fallbackCode, "unknown-error");
        }
        final String className = throwable.getClass().getSimpleName();
        final String rawMessage = throwable.getMessage();
        if (StringUtils.isBlank(rawMessage)) {
            return truncate(className);
        }
        final String cleaned = sanitizeText(rawMessage);
        if (StringUtils.isBlank(cleaned)) {
            return truncate(className);
        }
        return truncate(className + ": " + cleaned);
    }

    public static String sanitizeText(String rawText) {
        if (StringUtils.isBlank(rawText)) {
            return "";
        }
        String sanitized = SECRET_FRAGMENT_PATTERN.matcher(rawText).replaceAll("$1=[REDACTED]");
        sanitized = SQL_FRAGMENT_PATTERN.matcher(sanitized).replaceAll("[SQL]");
        sanitized = FILE_URI_PATTERN.matcher(sanitized).replaceAll("[PATH]");
        sanitized = WINDOWS_PATH_PATTERN.matcher(sanitized).replaceAll("[PATH]");
        sanitized = UNIX_PATH_PATTERN.matcher(sanitized).replaceAll("[PATH]");
        sanitized = KEYSTORE_FILENAME_PATTERN.matcher(sanitized).replaceAll("[KEYSTORE]");
        sanitized = WHITESPACE_PATTERN.matcher(sanitized).replaceAll(" ").trim();
        return truncate(sanitized);
    }

    private static String truncate(String value) {
        if (value == null) {
            return null;
        }
        if (value.length() <= MAX_SUMMARY_LENGTH) {
            return value;
        }
        return value.substring(0, MAX_SUMMARY_LENGTH - 3) + "...";
    }
}
