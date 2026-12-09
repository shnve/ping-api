package fr.shom.ping.utils;

import java.net.InetAddress;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

// PISAC (spec-002 V11-13): anti-SSRF sin red (resolucion DNS simulada)
class ExternalUrlSafetyValidatorTest {

    private static InetAddress ip(String literal) {
        try {
            return InetAddress.getByName(literal);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private final Map<String, String> dns = Map.of(
        "publico.example.org", "93.184.216.34",
        "loopback.example.org", "127.0.0.1",
        "privado.example.org", "10.1.2.3",
        "linklocal.example.org", "169.254.169.254",
        "cgnat.example.org", "100.64.0.1",
        "ula.example.org", "fd00::1");

    private final ExternalUrlSafetyValidator validator = new ExternalUrlSafetyValidator(host -> {
        final String literal = dns.get(host);
        return literal == null ? new InetAddress[0] : new InetAddress[]{ip(literal)};
    });

    @Test
    void acceptsPublicHttpAndHttps() {
        assertThat(validator.isSafe("http://publico.example.org/doc")).isTrue();
        assertThat(validator.isSafe("https://publico.example.org:443/doc")).isTrue();
    }

    @Test
    void rejectsNonHttpSchemesCredentialsAndOddPorts() {
        assertThat(validator.isSafe("file:///etc/passwd")).isFalse();
        assertThat(validator.isSafe("ftp://publico.example.org/x")).isFalse();
        assertThat(validator.isSafe("http://user:pass@publico.example.org/")).isFalse();
        assertThat(validator.isSafe("http://publico.example.org:8080/")).isFalse();
        assertThat(validator.isSafe("no es una url")).isFalse();
        assertThat(validator.isSafe(null)).isFalse();
        assertThat(validator.isSafe("")).isFalse();
    }

    @Test
    void blocksAdditionalReservedIpv4Ranges() {
        for (String literal : new String[]{"192.0.0.1", "198.18.0.1", "198.19.255.254", "240.0.0.1", "250.1.1.1", "255.255.255.255"}) {
            assertThat(ExternalUrlSafetyValidator.isForbiddenAddress(ip(literal))).as(literal).isTrue();
        }
        for (String literal : new String[]{"192.0.2.1", "198.17.255.255", "198.20.0.1", "239.255.255.1", "93.184.216.34"}) {
            // 192.0.2.0/24 (TEST-NET-1) y vecinos no entran en los rangos pedidos; 239.x es multicast (bloqueado por isMulticastAddress)
            assertThat(ExternalUrlSafetyValidator.isForbiddenAddress(ip(literal))).as(literal)
                .isEqualTo(literal.startsWith("239."));
        }
    }

    @Test
    void rejectsHostsResolvingToNewlyBlockedRanges() {
        final ExternalUrlSafetyValidator custom = new ExternalUrlSafetyValidator(host -> new InetAddress[]{ip("198.18.5.5")});
        assertThat(custom.isSafe("https://cualquiera.example.org/")).isFalse();
    }

    @Test
    void rejectsHostsResolvingToInternalRanges() {
        for (String host : new String[]{"loopback", "privado", "linklocal", "cgnat", "ula"}) {
            assertThat(validator.isSafe("http://" + host + ".example.org/")).as(host).isFalse();
        }
        assertThat(validator.isSafe("http://desconocido.example.org/")).isFalse();
        assertThat(validator.isSafe("http://127.0.0.1/")).isFalse();
    }
}
