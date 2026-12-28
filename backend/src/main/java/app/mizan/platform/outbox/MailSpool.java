package app.mizan.platform.outbox;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Where an e-mail that carries a one-time secret goes: a file {@code {documentId}.eml} in a directory of the server
 * ({@code app.outbox.spool-dir}) that only its operator reads. No endpoint, log line, job payload or database row holds
 * the secret; the outbox shows the message with the secret left out.
 */
@Component
class MailSpool {

    private final Path directory;

    MailSpool(@Value("${app.outbox.spool-dir:}") String directory) {
        this.directory = directory == null || directory.isBlank()
                ? Path.of(System.getProperty("java.io.tmpdir"), "mizan-outbox") : Path.of(directory.strip());
    }

    void write(UUID documentId, String rfc822) {
        try {
            Files.createDirectories(directory);
            Files.write(directory.resolve(documentId + ".eml"), rfc822.getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            throw new UncheckedIOException("The mail spool " + directory + " cannot be written", e);
        }
    }
}
