package app.mizan.commerce.web;

import app.mizan.platform.web.PageResponse;
import app.mizan.platform.entity.EntityContext;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The product catalog with the request entity's current unit costs. */
@RestController
@Tag(name = CommerceApi.TAG, description = CommerceApi.TAG_DESCRIPTION)
public class ProductsController {

    private final CommerceReads reads;
    private final EntityContext entityContext;

    ProductsController(CommerceReads reads, EntityContext entityContext) {
        this.reads = reads;
        this.entityContext = entityContext;
    }

    @GetMapping("/api/products")
    @PreAuthorize(CommerceApi.READ)
    @Operation(summary = "List products by SKU (page is zero-based)",
            description = "Filters: q (SKU or name, case-insensitive), category, active, costSource=LANDED (products with "
                    + "a landed cost). include=costs adds costHistory. Each product carries the "
                    + "standard unit cost of the request's legal entity effective on the business date.")
    @Parameter(name = "X-Mizan-Entity", in = ParameterIn.HEADER, description = CommerceApi.ENTITY_HEADER_DESCRIPTION,
            schema = @Schema(type = "string", format = "uuid"))
    public PageResponse<ProductDto> list(
            @RequestParam(name = "q", required = false) @Size(min = 1, max = 64) String q,
            @RequestParam(name = "category", required = false) @Pattern(regexp = "^[A-Z][A-Z0-9_]*$") String category,
            @RequestParam(name = "active", required = false) Boolean active,
            @RequestParam(name = "include", required = false) @Pattern(regexp = "^costs$") String include,
            @RequestParam(name = "costSource", required = false) @Pattern(regexp = "^[A-Z_]{1,20}$") String costSource,
            @RequestParam(name = "page", defaultValue = "0") @Min(0) int page,
            @RequestParam(name = "size", defaultValue = "50") @Min(1) @Max(200) int size) {
        return reads.products(entityContext.requireEntityId(), q, category, active, include != null,
                costSource, page, size);
    }
}
