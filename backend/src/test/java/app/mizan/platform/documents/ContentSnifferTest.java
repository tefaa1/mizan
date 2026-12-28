package app.mizan.platform.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.platform.web.DomainException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

/** Uploads are checked against what their bytes are, not just what the client declares. */
class ContentSnifferTest {

    static final byte[] PDF = "%PDF-1.7\n1 0 obj\n".getBytes(StandardCharsets.US_ASCII);
    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 13};
    static final byte[] ZIP = {'P', 'K', 3, 4, 20, 0, 0, 0};
    static final byte[] EXE = {'M', 'Z', (byte) 0x90, 0, 3, 0, 0, 0, 4, 0, 0, 0};
    static final byte[] CSV = "date,amount\n2026-12-01,125.50\n".getBytes(StandardCharsets.UTF_8);

    @Test
    void acceptsMatchingTypesAndNormalizesThem() {
        assertThat(ContentSniffer.verify("application/pdf", "statement.pdf", PDF)).isEqualTo("application/pdf");
        assertThat(ContentSniffer.verify("IMAGE/PNG", "receipt.png", PNG)).isEqualTo("image/png");
        assertThat(ContentSniffer.verify("text/csv; charset=utf-8", "bank.csv", CSV)).isEqualTo("text/csv;charset=UTF-8");
        assertThat(ContentSniffer.verify(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "bank.xlsx", ZIP))
                .isEqualTo("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
        assertThat(ContentSniffer.verify("application/octet-stream", "blob.bin", PDF))
                .isEqualTo("application/octet-stream");
    }

    @Test
    void storesCsvFromExcelBrowsersAsCsv() {
        assertThat(ContentSniffer.verify("application/vnd.ms-excel", "BANK.CSV", CSV)).isEqualTo("text/csv");
    }

    @Test
    void refusesContentThatIsSomethingElse() {
        assertThatThrownBy(() -> ContentSniffer.verify("application/pdf", "x.pdf", PNG))
                .isInstanceOfSatisfying(DomainException.class, e -> {
                    assertThat(e.code()).isEqualTo("content_type_mismatch");
                    assertThat(e.status().value()).isEqualTo(415);
                });
        assertThatThrownBy(() -> ContentSniffer.verify("text/csv", "x.csv", PDF))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo("content_type_mismatch"));
        assertThatThrownBy(() -> ContentSniffer.verify("application/vnd.ms-excel", "x.xls", CSV))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo("content_type_mismatch"));
    }

    @Test
    void neverStoresExecutablesWhateverTheDeclaredType() {
        assertThatThrownBy(() -> ContentSniffer.verify("application/octet-stream", "setup.exe", EXE))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo("content_type_mismatch"));
        byte[] elf = {0x7f, 'E', 'L', 'F', 2, 1, 1, 0};
        assertThatThrownBy(() -> ContentSniffer.verify("text/plain", "run", elf))
                .isInstanceOf(DomainException.class);
    }

    @Test
    void refusesMalformedAndWildcardTypes() {
        assertThatThrownBy(() -> ContentSniffer.verify("not a type", "x", CSV))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo("unsupported_content_type"));
        assertThatThrownBy(() -> ContentSniffer.verify("*/*", "x", CSV))
                .isInstanceOfSatisfying(DomainException.class,
                        e -> assertThat(e.code()).isEqualTo("unsupported_content_type"));
    }

    @Test
    void textWithNulBytesIsBinary() {
        byte[] binary = {'a', 'b', 0, 'c'};
        assertThat(ContentSniffer.sniff(binary)).isEqualTo(ContentSniffer.Kind.BINARY);
        assertThat(ContentSniffer.sniff(CSV)).isEqualTo(ContentSniffer.Kind.TEXT);
    }
}
