package fr.shom.ping.controller;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpHeaders;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidationException;
import org.springframework.security.oauth2.jwt.JwtValidators;

// PISAC: utilitario offline de tokens JWT con estructura real de Keycloak (ping-pro y ping-public) para @WebMvcTest
public final class PingJwtTestSupport {

    public static final String PRO_ISSUER = "http://localhost:8180/realms/ping-pro";
    public static final String PUBLIC_ISSUER = "http://localhost:8180/realms/ping-public";

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Base64.Encoder BASE64_URL_ENCODER = Base64.getUrlEncoder().withoutPadding();
    private static final Base64.Decoder BASE64_URL_DECODER = Base64.getUrlDecoder();

    private PingJwtTestSupport() {
    }

    public static String bearerFunctionalAdmin(String email) {
        return "Bearer " + buildToken(PRO_ISSUER, email, List.of("functional-admin"), Instant.now().plusSeconds(300));
    }

    public static String bearerServiceUser(String email) {
        return "Bearer " + buildToken(PRO_ISSUER, email, List.of("service-user"), Instant.now().plusSeconds(300));
    }

    public static String bearerPublicUser(String email) {
        return "Bearer " + buildToken(PUBLIC_ISSUER, email, List.of(), Instant.now().plusSeconds(300));
    }

    public static String bearerExpiredFunctionalAdmin(String email) {
        return "Bearer " + buildToken(PRO_ISSUER, email, List.of("functional-admin"), Instant.now().minusSeconds(300));
    }

    public static String bearerUntrustedIssuer(String email) {
        return "Bearer " + buildToken("https://untrusted.example.org/realms/fake", email,
                List.of("functional-admin"), Instant.now().plusSeconds(300));
    }

    public static HttpHeaders authHeader(String bearerValue) {
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, bearerValue);
        return headers;
    }

    public static String buildToken(String issuer, String preferredUsername, List<String> pingApiRoles,
            Instant expiresAt) {
        try {
            Instant issuedAt = expiresAt.minusSeconds(60);
            Map<String, Object> header = Map.of("alg", "RS256", "typ", "JWT");
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("iss", issuer);
            payload.put("sub", UUID.randomUUID().toString());
            payload.put("preferred_username", preferredUsername);
            payload.put("email", preferredUsername);
            payload.put("iat", issuedAt.getEpochSecond());
            payload.put("exp", expiresAt.getEpochSecond());
            if (pingApiRoles != null && !pingApiRoles.isEmpty()) {
                payload.put("resource_access", Map.of("ping-api", Map.of("roles", pingApiRoles)));
            }

            String encodedHeader = BASE64_URL_ENCODER.encodeToString(OBJECT_MAPPER.writeValueAsBytes(header));
            String encodedPayload = BASE64_URL_ENCODER.encodeToString(OBJECT_MAPPER.writeValueAsBytes(payload));
            String encodedSignature = BASE64_URL_ENCODER.encodeToString("pisac-offline-test-sig".getBytes(StandardCharsets.UTF_8));
            return encodedHeader + "." + encodedPayload + "." + encodedSignature;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to build offline test JWT", ex);
        }
    }

    public static JwtDecoder createOfflineDecoder(String expectedIssuer) {
        OAuth2TokenValidator<Jwt> validator = JwtValidators.createDefaultWithIssuer(expectedIssuer);
        return token -> {
            String[] parts = token.split("\\.");
            if (parts.length != 3) {
                throw new BadJwtException("Malformed compact JWT");
            }
            Map<String, Object> headers;
            Map<String, Object> claims;
            try {
                headers = OBJECT_MAPPER.readValue(BASE64_URL_DECODER.decode(parts[0]),
                        new TypeReference<Map<String, Object>>() {
                        });
                claims = OBJECT_MAPPER.readValue(BASE64_URL_DECODER.decode(parts[1]),
                        new TypeReference<Map<String, Object>>() {
                        });
            } catch (Exception ex) {
                throw new BadJwtException("Cannot decode compact JWT payload", ex);
            }

            Instant iat = toInstant(claims.get("iat"));
            Instant exp = toInstant(claims.get("exp"));
            Map<String, Object> normalizedClaims = new LinkedHashMap<>(claims);
            if (iat != null) {
                normalizedClaims.put("iat", iat);
            }
            if (exp != null) {
                normalizedClaims.put("exp", exp);
            }

            Jwt jwt = new Jwt(token, iat, exp, headers, normalizedClaims);
            OAuth2TokenValidatorResult result = validator.validate(jwt);
            if (result.hasErrors()) {
                throw new JwtValidationException("JWT validation failed", result.getErrors());
            }
            return jwt;
        };
    }

    private static Instant toInstant(Object epochSeconds) {
        if (epochSeconds instanceof Number number) {
            return Instant.ofEpochSecond(number.longValue());
        }
        return null;
    }
}
