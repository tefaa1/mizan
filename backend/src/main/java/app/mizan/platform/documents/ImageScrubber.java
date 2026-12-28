package app.mizan.platform.documents;

import app.mizan.platform.web.DomainException;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.Map;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import org.springframework.http.HttpStatus;

/**
 * r2a 6.1 uploads: JPEG and PNG images are decoded and re-encoded before storage, which drops every metadata block
 * (EXIF, GPS, comments). PDFs are kept as they are.
 */
final class ImageScrubber {

    /** Decoding takes about 4 bytes a pixel, whatever the size of the file: 40 megapixels is 160 MB. */
    static final long MAX_PIXELS = 40_000_000L;

    private ImageScrubber() {
    }

    /** Reads the dimensions from the header, before any pixel is decoded. */
    private static void requireReasonableSize(byte[] content) throws IOException {
        try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(content))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) {
                return; // reencode answers unreadable_image
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                long pixels = (long) reader.getWidth(0) * reader.getHeight(0);
                if (pixels > MAX_PIXELS) {
                    throw new DomainException("image_too_large", "The image has more than 40 megapixels.",
                            HttpStatus.UNPROCESSABLE_CONTENT, Map.of("maxPixels", MAX_PIXELS, "pixels", pixels));
                }
            } finally {
                reader.dispose();
            }
        }
    }

    static byte[] reencode(byte[] content, String contentType) {
        try {
            requireReasonableSize(content);
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(content));
            if (image == null) {
                throw new DomainException("unreadable_image", "The image could not be read.",
                        HttpStatus.UNPROCESSABLE_CONTENT);
            }
            if ("image/jpeg".equals(contentType) && image.getColorModel().hasAlpha()) {
                BufferedImage rgb = new BufferedImage(image.getWidth(), image.getHeight(), BufferedImage.TYPE_INT_RGB);
                rgb.getGraphics().drawImage(image, 0, 0, null);
                image = rgb;
            }
            ByteArrayOutputStream out = new ByteArrayOutputStream(content.length);
            if (!ImageIO.write(image, "image/png".equals(contentType) ? "png" : "jpg", out)) {
                throw new IllegalStateException("No image writer for " + contentType);
            }
            return out.toByteArray();
        } catch (IOException e) {
            throw new DomainException("unreadable_image", "The image could not be read.",
                    HttpStatus.UNPROCESSABLE_CONTENT);
        }
    }
}
