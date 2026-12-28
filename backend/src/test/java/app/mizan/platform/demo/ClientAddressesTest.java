package app.mizan.platform.demo;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ClientAddressesTest {

    @Test
    void ipv4AddressesAreKeysAsTheyAre() {
        assertThat(ClientAddresses.rateLimitKey("203.0.113.7")).isEqualTo("203.0.113.7");
        assertThat(ClientAddresses.rateLimitKey(" 203.0.113.7 ")).isEqualTo("203.0.113.7");
    }

    @Test
    void ipv4MappedIpv6AddressesCountAsTheIpv4Address() {
        assertThat(ClientAddresses.rateLimitKey("::ffff:203.0.113.7")).isEqualTo("203.0.113.7");
    }

    @Test
    void ipv6ClientsAreKeyedByTheirSlash64() {
        String key = ClientAddresses.rateLimitKey("2001:db8:1:2:aaaa:bbbb:cccc:dddd");

        assertThat(key).endsWith("/64");
        assertThat(ClientAddresses.rateLimitKey("2001:db8:1:2::1")).as("same /64, other host").isEqualTo(key);
        assertThat(ClientAddresses.rateLimitKey("2001:db8:1:3::1")).as("next /64").isNotEqualTo(key);
    }

    @Test
    void anythingElseIsUsedVerbatim() {
        assertThat(ClientAddresses.rateLimitKey(null)).isEqualTo("unknown");
        assertThat(ClientAddresses.rateLimitKey(" ")).isEqualTo("unknown");
        assertThat(ClientAddresses.rateLimitKey("browser-7")).isEqualTo("browser-7");
    }
}
