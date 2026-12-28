package app.mizan.intake.internal.pipeline;

import app.mizan.platform.web.DomainException;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * The hosted demo reads only the generated sample files (r3.md 12), so nobody can leave real customer data on it.
 * The hashes are bundled; {@code SyntheticFilesTest} compares them with the generator.
 */
@Component
public class SyntheticFiles {

    static final String LIST = "intake/synthetic-files.sha256";

    private final Set<String> allowed;

    public SyntheticFiles(@Value("${app.demo.hosted:false}") boolean hosted) {
        this.allowed = hosted ? load() : null;
    }

    /** 422 {@code synthetic_files_only} on the hosted demo for any other file. */
    public void check(byte[] bytes) {
        if (allowed != null && !allowed.contains(sha256(bytes))) {
            throw new DomainException("synthetic_files_only",
                    "This public demo reads only its own sample files. Download one from the demo page",
                    HttpStatus.UNPROCESSABLE_ENTITY);
        }
    }

    static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    static Set<String> load() {
        try (InputStream in = SyntheticFiles.class.getClassLoader().getResourceAsStream(LIST)) {
            if (in == null) {
                throw new IllegalStateException("Missing " + LIST);
            }
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().map(line -> line.split(" ")[0])
                    .filter(line -> !line.isBlank()).collect(Collectors.toUnmodifiableSet());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
