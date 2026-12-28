package app.mizan.platform.demo;

import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;

/**
 * Turns the client address of a request into the key of its sandbox rate limit.
 *
 * <p>The address is whatever the servlet container resolved: the TCP peer, or the client named by a trusted proxy in
 * {@code X-Forwarded-For} (see {@code server.forward-headers-strategy} and {@code web/nginx.conf}). IPv4 addresses are
 * keys as they are. An IPv6 client usually controls a whole /64 network (one per household or VM), so it is keyed by
 * that network: otherwise it could rotate through addresses and create unlimited sandboxes. IPv4-mapped IPv6
 * addresses ({@code ::ffff:a.b.c.d}) count as the IPv4 address.
 */
final class ClientAddresses {

    private static final int IPV6_NETWORK_BYTES = 8;

    private ClientAddresses() {
    }

    static String rateLimitKey(String remoteAddress) {
        if (remoteAddress == null || remoteAddress.isBlank()) {
            return "unknown";
        }
        String literal = remoteAddress.strip();
        try {
            InetAddress address = InetAddress.ofLiteral(literal);
            if (address instanceof Inet6Address ipv6) {
                byte[] bytes = ipv6.getAddress();
                if (isIpv4Mapped(bytes)) {
                    return InetAddress.getByAddress(Arrays.copyOfRange(bytes, 12, 16)).getHostAddress();
                }
                Arrays.fill(bytes, IPV6_NETWORK_BYTES, bytes.length, (byte) 0);
                return InetAddress.getByAddress(bytes).getHostAddress() + "/64";
            }
            return address.getHostAddress();
        } catch (IllegalArgumentException | UnknownHostException e) {
            // not an IP literal (a test name, a unix socket): use it as it is
            return literal;
        }
    }

    private static boolean isIpv4Mapped(byte[] bytes) {
        for (int i = 0; i < 10; i++) {
            if (bytes[i] != 0) {
                return false;
            }
        }
        return bytes[10] == (byte) 0xff && bytes[11] == (byte) 0xff;
    }
}
