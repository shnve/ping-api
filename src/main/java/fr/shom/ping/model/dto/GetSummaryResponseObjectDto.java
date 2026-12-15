package fr.shom.ping.model.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.Serial;
import java.io.Serializable;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import org.grad.secom.core.models.GetSummaryResponseObject;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

// PISAC (spec-004 V11-07): respuesta JSON de /v1/object/summary sin propiedades nulas (IEC 63173-2 / SECOMLib)
@EqualsAndHashCode(callSuper = true)
@Data
@NoArgsConstructor
@JsonInclude(NON_NULL)
public class GetSummaryResponseObjectDto extends GetSummaryResponseObject implements Serializable {
    @Serial
    private static final long serialVersionUID = -6391827451092837461L;
}
