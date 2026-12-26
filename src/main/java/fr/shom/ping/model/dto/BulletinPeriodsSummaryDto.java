package fr.shom.ping.model.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.io.Serial;
import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Builder.Default;
import lombok.Data;
import lombok.NoArgsConstructor;

// PISAC: catalogo dinamico de periodos mensuales y anuales disponibles para boletines publicos
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Schema(name = "Bulletin Periods Catalog DTO")
public class BulletinPeriodsSummaryDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    @Default
    private List<BulletinPeriodDto> monthly = new ArrayList<>();

    @Default
    private List<BulletinPeriodDto> annual = new ArrayList<>();
}
