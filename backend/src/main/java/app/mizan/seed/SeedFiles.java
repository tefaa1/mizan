package app.mizan.seed;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import javax.imageio.ImageIO;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/** Small deterministic files of the R2 seed: receipt images, a bank letter PDF, Shopify-shaped order bodies. */
final class SeedFiles {

    private static final ZoneId CAIRO = ZoneId.of("Africa/Cairo");

    private SeedFiles() {
    }

    static String cairo(LocalDateTime local) {
        return local.atZone(CAIRO).toOffsetDateTime().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME);
    }

    static String money(long minor) {
        return BigDecimal.valueOf(minor).movePointLeft(2).setScale(2, RoundingMode.UNNECESSARY).toPlainString();
    }

    /** A small JPEG receipt; with {@code exifGps} an APP1 Exif segment holding a GPS IFD follows SOI. */
    static byte[] receipt(String text, boolean exifGps) {
        BufferedImage image = new BufferedImage(240, 120, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = image.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 240, 120);
        g.setColor(Color.BLACK);
        // no fonts in the runtime image: the receipt is bars derived from its text
        int x = 10;
        for (char c : text.toCharArray()) {
            int w = 1 + (c % 4);
            g.fillRect(x, 20 + (c % 30), w, 60);
            x += w + 2;
            if (x > 230) {
                break;
            }
        }
        g.dispose();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try {
            ImageIO.write(image, "jpg", out);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        byte[] jpeg = out.toByteArray();
        if (!exifGps) {
            return jpeg;
        }
        byte[] app1 = exifWithGps();
        ByteArrayOutputStream withExif = new ByteArrayOutputStream();
        withExif.write(jpeg, 0, 2);
        withExif.write(0xFF);
        withExif.write(0xE1);
        int length = app1.length + 2;
        withExif.write(length >> 8);
        withExif.write(length & 0xFF);
        withExif.writeBytes(app1);
        withExif.write(jpeg, 2, jpeg.length - 2);
        return withExif.toByteArray();
    }

    /** "Exif\0\0" + a big-endian TIFF with IFD0 holding one GPSInfo pointer and a GPS IFD with latitude ref "N". */
    private static byte[] exifWithGps() {
        ByteArrayOutputStream b = new ByteArrayOutputStream();
        b.writeBytes("Exif".getBytes(StandardCharsets.US_ASCII));
        b.write(0);
        b.write(0);
        int[] tiff = {
                'M', 'M', 0, 42, 0, 0, 0, 8,
                // IFD0: 1 entry, GPSInfo (0x8825), LONG, count 1, offset 26
                0, 1, 0x88, 0x25, 0, 4, 0, 0, 0, 1, 0, 0, 0, 26, 0, 0, 0, 0,
                // GPS IFD at 26: 1 entry, GPSLatitudeRef (1), ASCII, count 2, "N\0"
                0, 1, 0, 1, 0, 2, 0, 0, 0, 2, 'N', 0, 0, 0, 0, 0, 0, 0};
        for (int v : tiff) {
            b.write(v);
        }
        return b.toByteArray();
    }

    /** A one-page PDF bank letter (fictional). */
    static byte[] bankLetter() {
        String content = "BT /F1 14 Tf 72 720 Td (Nile Valley Bank / Pyramid Commercial Bank - fictional) Tj ET\n"
                + "BT /F1 12 Tf 72 690 Td (Account confirmation for Cairo Print House \\(fictional\\)) Tj ET\n"
                + "BT /F1 12 Tf 72 670 Td (IBAN EG78 0092 0045 2000 0000 3113 0056 2) Tj ET\n";
        List<String> objects = new ArrayList<>();
        objects.add("<< /Type /Catalog /Pages 2 0 R >>");
        objects.add("<< /Type /Pages /Kids [3 0 R] /Count 1 >>");
        objects.add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 595 842] /Contents 4 0 R "
                + "/Resources << /Font << /F1 5 0 R >> >> >>");
        objects.add("<< /Length " + content.length() + " >>\nstream\n" + content + "endstream");
        objects.add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>");
        StringBuilder pdf = new StringBuilder("%PDF-1.4\n");
        List<Integer> offsets = new ArrayList<>();
        for (int i = 0; i < objects.size(); i++) {
            offsets.add(pdf.length());
            pdf.append(i + 1).append(" 0 obj\n").append(objects.get(i)).append("\nendobj\n");
        }
        int xref = pdf.length();
        pdf.append("xref\n0 ").append(objects.size() + 1).append("\n0000000000 65535 f \n");
        for (int offset : offsets) {
            pdf.append(String.format("%010d 00000 n \n", offset));
        }
        pdf.append("trailer\n<< /Size ").append(objects.size() + 1).append(" /Root 1 0 R >>\nstartxref\n")
                .append(xref).append("\n%%EOF\n");
        return pdf.toString().getBytes(StandardCharsets.ISO_8859_1);
    }

    /** A COD Shopify-shaped {@code orders/create} body with one line and free delivery (own riders, r2a 9.5). */
    static ObjectNode shopifyOrder(JsonMapper json, long orderId, int number, LocalDateTime at, String sku, int qty,
            long unitMinor) {
        long gross = unitMinor * qty;
        long vat = BigDecimal.valueOf(gross * 14).divide(BigDecimal.valueOf(114), 0, RoundingMode.HALF_UP)
                .longValueExact();
        ObjectNode b = json.createObjectNode();
        b.put("id", orderId).put("admin_graphql_api_id", "gid://shopify/Order/" + orderId).put("name", "#SB" + number)
                .put("order_number", number).put("email", "rider.customer" + number + "@example.com")
                .put("phone", "+20100" + String.format("%07d", number)).put("created_at", cairo(at))
                .put("updated_at", cairo(at)).put("processed_at", cairo(at)).putNull("cancelled_at")
                .putNull("cancel_reason").put("currency", "EGP").put("presentment_currency", "EGP")
                .put("financial_status", "pending").putNull("fulfillment_status").put("taxes_included", true);
        b.putArray("payment_gateway_names").add("Cash on Delivery (COD)");
        b.put("total_line_items_price", money(gross)).put("total_discounts", "0.00").put("subtotal_price", money(gross))
                .put("total_shipping_price", "0.00").put("total_tax", money(vat)).put("total_price", money(gross))
                .put("total_outstanding", money(gross));
        b.putArray("discount_codes");
        b.put("tags", "own-riders").putNull("note");
        long customerId = 8_800_000L + number;
        b.putObject("customer").put("id", customerId).put("first_name", "Rider").put("last_name", "Customer " + number)
                .put("email", "rider.customer" + number + "@example.com")
                .put("phone", "+20100" + String.format("%07d", number));
        b.putObject("shipping_address").put("first_name", "Rider").put("last_name", "Customer " + number)
                .put("address1", number + " Tahrir St").put("city", "Cairo").put("province", "Cairo")
                .put("country", "Egypt").put("country_code", "EG")
                .put("phone", "+20100" + String.format("%07d", number));
        ObjectNode li = b.putArray("line_items").addObject();
        li.put("id", orderId * 100 + 1).put("sku", sku).put("title", sku).put("quantity", qty)
                .put("price", money(unitMinor)).put("total_discount", "0.00").put("grams", 400).put("taxable", true)
                .put("requires_shipping", true);
        li.putArray("discount_allocations");
        taxLine(li.putArray("tax_lines"), vat);
        ObjectNode sl = b.putArray("shipping_lines").addObject();
        sl.put("code", "STANDARD").put("title", "Free delivery").put("price", "0.00");
        taxLine(sl.putArray("tax_lines"), 0);
        return b;
    }

    private static void taxLine(ArrayNode lines, long vat) {
        lines.addObject().put("title", "VAT").put("rate", new BigDecimal("0.14")).put("price", money(vat));
    }
}
