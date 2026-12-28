package app.mizan.platform.auth;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PasswordHasherTest {

    @Test
    void hashesWithASaltAndVerifies() {
        String hash = PasswordHasher.hash("correct horse battery");

        assertThat(hash).startsWith("$pbkdf2-sha256$").isNotEqualTo(PasswordHasher.hash("correct horse battery"));
        assertThat(PasswordHasher.verify("correct horse battery", hash)).isTrue();
        assertThat(PasswordHasher.verify("correct horse batterz", hash)).isFalse();
        assertThat(PasswordHasher.verify("x", "garbage")).isFalse();
    }

    @Test
    void refusesShortAndCommonPasswords() {
        assertThat(PasswordHasher.acceptable("short")).isFalse();
        assertThat(PasswordHasher.acceptable("password1234")).isFalse();
        assertThat(PasswordHasher.acceptable("a long enough phrase")).isTrue();
    }
}
