package app.mizan.platform.documents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import app.mizan.platform.web.DomainException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

/** SEC-A9: an image is measured before it is decoded. */
class ImageScrubberTest {

    static byte[] png() throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", out);
        return out.toByteArray();
    }

    @Test
    void anOrdinaryImageIsReencoded() throws Exception {
        assertThat(ImageScrubber.reencode(png(), "image/png")).isNotEmpty();
    }

    @Test
    void aSmallFileThatClaimsManyPixelsIsRefused() throws Exception {
        byte[] bomb = png();
        ByteBuffer header = ByteBuffer.wrap(bomb);
        header.putInt(16, 60_000).putInt(20, 60_000); // IHDR width and height
        CRC32 crc = new CRC32();
        crc.update(bomb, 12, 17);
        header.putInt(29, (int) crc.getValue());
        assertThatThrownBy(() -> ImageScrubber.reencode(bomb, "image/png"))
                .isInstanceOfSatisfying(DomainException.class, e -> assertThat(e.code()).isEqualTo("image_too_large"));
    }
}
