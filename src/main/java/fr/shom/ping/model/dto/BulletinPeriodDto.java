package fr.shom.ping.model.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import io.swagger.v3.oas.annotations.media.Schema;
import java.io.Serial;
import java.io.Serializable;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

// PISAC: resumen estadistico de un periodo (mensual o anual) de boletines publicos
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonInclude(NON_NULL)
@Schema(name = "Bulletin Period Summary DTO")
public class BulletinPeriodDto implements Serializable {

    @Serial
    private static final long serialVersionUID = 1L;

    private int year;

    private Integer month;

    private long totalCount;

    private long inForceCount;

    private long cancelledCount;
}
