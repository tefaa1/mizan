package app.mizan.seed.generator;

import app.mizan.seed.generator.GeneratedWorld.Product;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The fictional Sahra Botanicals catalog from {@code seed/catalog/products.json}. */
public record Catalog(List<Product> products, int packagingGrams, long vatRateBp) {

    public static Catalog load() {
        try (InputStream in = Catalog.class.getResourceAsStream("/seed/catalog/products.json")) {
            if (in == null) {
                throw new IllegalStateException("missing /seed/catalog/products.json");
            }
            JsonNode root = JsonMapper.builder().build().readTree(in);
            List<Product> products = new ArrayList<>();
            for (JsonNode p : root.get("products")) {
                products.add(new Product(p.get("sku").asString(), p.get("nameEn").asString(),
                        p.get("nameAr").asString(), p.get("category").asString(), p.get("priceMinor").asLong(),
                        p.get("unitCostMinor").asLong(), p.get("grams").asInt()));
            }
            return new Catalog(List.copyOf(products), root.get("packagingGrams").asInt(),
                    root.get("vatRateBp").asLong());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public Product bySku(String sku) {
        return products.stream().filter(p -> p.sku().equals(sku)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("unknown sku " + sku));
    }
}
