package fr.shom.ping.model.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import fr.shom.ping.model.enums.GlobalWarningType;
import fr.shom.ping.model.enums.SerieType;
import fr.shom.ping.model.enums.WarningHazardTypeGeneral;
import fr.shom.ping.model.enums.WarningStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.Serial;
import java.io.Serializable;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Builder.Default;
import lombok.Data;
import lombok.NoArgsConstructor;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

// PISAC: elemento resumido de una publicacion historica (PUBLISHED o CANCELLED) dentro de un boletin
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(NON_NULL)
@Schema(name = "Bulletin Item Summary DTO")
public class BulletinItemSummaryDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private UUID id;

    private UUID serieId;

    private String nameOfSeries;

    private String internationalSerieName;

    private SerieType serieType;

    private GlobalWarningType globalWarningType;

    private Integer warningNumber;

    private Integer year;

    private WarningStatus status;

    private Instant publicationTime;

    private Instant cancellationDate;

    private WarningHazardTypeGeneral warningHazardTypeGeneral;

    @Default
    private Map<String, Set<String>> generalAreas = new LinkedHashMap<>();

    @Default
    private Map<String, Set<String>> localities = new LinkedHashMap<>();
}
