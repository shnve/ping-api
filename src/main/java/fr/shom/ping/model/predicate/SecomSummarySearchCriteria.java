package fr.shom.ping.model.predicate;

import fr.shom.ping.validation.NoHtml;
import fr.shom.ping.validation.ValidContainerTypeEnum;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Min;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.experimental.SuperBuilder;
import org.grad.secom.core.models.enums.ContainerTypeEnum;
import org.grad.secom.core.models.enums.SECOM_DataProductType;

import static fr.shom.ping.service.SecomService.PRODUCT_VERSION;
import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.NOT_REQUIRED;

// PISAC (spec-004 V11-07/V11-08): criterios comunes de descubrimiento y filtrado SECOM v1 (IEC 63173-2 §7.3.3)
@Data
@SuperBuilder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "Secom GetSummaryResponseObject search criteria")
public class SecomSummarySearchCriteria {

    public static final String VENEZUELA_WKT_EXAMPLE =
        "POLYGON((-67.2 10.5, -66.7 10.5, -66.7 10.8, -67.2 10.8, -67.2 10.5))";

    @Schema(description = "Type of container", requiredMode = NOT_REQUIRED, example = "1")
    @ValidContainerTypeEnum(
        enumClass = ContainerTypeEnum.class,
        message = "validation.get-response-object.search-criteria.containerType.not-in-enum"
    )
    private Integer containerType;

    @Schema(description = "Data product type", example = "S124", requiredMode = NOT_REQUIRED)
    private SECOM_DataProductType dataProductType;

    @Schema(description = "Product version based on S-100", example = PRODUCT_VERSION, requiredMode = NOT_REQUIRED)
    @NoHtml
    private String productVersion;

    @Schema(
        description = "Search area geometry in WKT or EWKT (EPSG:4326, axis order: longitude latitude)",
        example = VENEZUELA_WKT_EXAMPLE,
        requiredMode = NOT_REQUIRED
    )
    @NoHtml
    private String geometry;

    @Schema(
        description = "Optional UN/LOCODE (5 uppercase letters; not supported for S-124 warnings, use geometry instead)",
        requiredMode = NOT_REQUIRED
    )
    @NoHtml
    private String unlocode;

    @Schema(
        description = "Start of validity window in UTC (ISO 8601 basic or extended)",
        example = "2026-01-01T00:00:00Z",
        requiredMode = NOT_REQUIRED
    )
    @NoHtml
    private String validFrom;

    @Schema(
        description = "End of validity window in UTC (ISO 8601 basic or extended)",
        example = "2026-12-31T23:59:59Z",
        requiredMode = NOT_REQUIRED
    )
    @NoHtml
    private String validTo;

    @Schema(description = "Pagination's page requested", requiredMode = NOT_REQUIRED, example = "1")
    @Min(0)
    private Integer page;

    @Schema(description = "Pagination's size requested", requiredMode = NOT_REQUIRED, example = "10")
    @Min(0)
    private Integer pageSize;
}
