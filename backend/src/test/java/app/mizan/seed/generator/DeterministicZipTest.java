package app.mizan.seed.generator;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

class DeterministicZipTest {

    @Test
    void thePlatformsLineSeparatorDoesNotChangeTheBytes() throws IOException {
        byte[] linux = DeterministicZip.normalize(zip("<?xml version=\"1.0\"?>\n<a>\n</a>"));
        byte[] windows = DeterministicZip.normalize(zip("<?xml version=\"1.0\"?>\r\n<a>\n</a>"));

        assertThat(linux).isEqualTo(windows);
        assertThat(DeterministicZip.normalize(linux)).isEqualTo(linux);
        assertThat(DeterministicZip.normalize(zip("<?xml version=\"1.0\"?><a/>"))).isNotEqualTo(linux);
    }

    private static byte[] zip(String part) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream out = new ZipOutputStream(bytes)) {
            out.putNextEntry(new ZipEntry("xl/part.xml"));
            out.write(part.getBytes(StandardCharsets.UTF_8));
            out.closeEntry();
        }
        return bytes.toByteArray();
    }
}
