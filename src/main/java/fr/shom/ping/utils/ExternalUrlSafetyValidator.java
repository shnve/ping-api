package fr.shom.ping.utils;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.Set;
import java.util.function.Function;

/**
 * PISAC (spec-002 V11-13): proteccion anti-SSRF para la verificacion automatica de enlaces externos de regulaciones.
 * Solo admite http/https hacia hosts publicos: rechaza credenciales embebidas, puertos no estandar y cualquier
 * destino que resuelva a direcciones loopback, privadas, link-local, CGNAT, multicast o no especificadas.
 */
public class ExternalUrlSafetyValidator {

    private static final Set<String> ALLOWED_SCHEMES = Set.of("http", "https");
    private static final Set<Integer> ALLOWED_PORTS = Set.of(-1, 80, 443);

    private final Function<String, InetAddress[]> resolver;

    public ExternalUrlSafetyValidator() {
        this(ExternalUrlSafetyValidator::resolve);
    }

    /** Costura de pruebas: permite simular la resolucion DNS sin red. */
    public ExternalUrlSafetyValidator(Function<String, InetAddress[]> resolver) {
        this.resolver = resolver;
    }

    public boolean isSafe(String link) {
        if (link == null || link.isBlank()) {
            return false;
        }
        final URI uri;
        try {
            uri = new URI(link.trim());
        } catch (Exception e) {
            return false;
        }
        final String scheme = uri.getScheme();
        final String host = uri.getHost();
        if (scheme == null || !ALLOWED_SCHEMES.contains(scheme.toLowerCase(java.util.Locale.ROOT))) {
            return false;
        }
        if (host == null || host.isBlank() || uri.getUserInfo() != null || !ALLOWED_PORTS.contains(uri.getPort())) {
            return false;
        }
        final InetAddress[] addresses;
        try {
            addresses = resolver.apply(host);
        } catch (RuntimeException e) {
            return false;
        }
        if (addresses == null || addresses.length == 0) {
            return false;
        }
        for (InetAddress address : addresses) {
            if (isForbiddenAddress(address)) {
                return false;
            }
        }
        return true;
    }

    static boolean isForbiddenAddress(InetAddress address) {
        if (address.isAnyLocalAddress() || address.isLoopbackAddress() || address.isLinkLocalAddress()
            || address.isSiteLocalAddress() || address.isMulticastAddress()) {
            return true;
        }
        final byte[] raw = address.getAddress();
        if (address instanceof Inet4Address) {
            final int first = raw[0] & 0xFF;
            final int second = raw[1] & 0xFF;
            final int third = raw[2] & 0xFF;
            // 0.0.0.0/8, CGNAT 100.64.0.0/10, 192.0.0.0/24, benchmarking 198.18.0.0/15, reservado 240.0.0.0/4 (incluye 255.255.255.255)
            return first == 0
                || (first == 100 && second >= 64 && second <= 127)
                || (first == 192 && second == 0 && third == 0)
                || (first == 198 && (second == 18 || second == 19))
                || first >= 240;
        }
        if (address instanceof Inet6Address) {
            // ULA fc00::/7
            return (raw[0] & 0xFE) == 0xFC;
        }
        return false;
    }

    private static InetAddress[] resolve(String host) {
        try {
            return InetAddress.getAllByName(host);
        } catch (UnknownHostException e) {
            return new InetAddress[0];
        }
    }
}
