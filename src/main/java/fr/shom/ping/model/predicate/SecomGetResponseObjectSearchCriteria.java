package fr.shom.ping.model.predicate;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import static io.swagger.v3.oas.annotations.media.Schema.RequiredMode.NOT_REQUIRED;

@Data
@EqualsAndHashCode(callSuper = true)
@ToString(callSuper = true)
@SuperBuilder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "Secom GetResponseObject search criteria")
public class SecomGetResponseObjectSearchCriteria extends SecomSummarySearchCriteria {

    @Schema(
        description = "Optional object ID (UUID). Leave empty to retrieve all published objects in the series.",
        requiredMode = NOT_REQUIRED
    )
    private UUID dataReference;
}
