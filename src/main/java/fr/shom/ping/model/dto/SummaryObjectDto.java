package fr.shom.ping.model.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.io.Serial;
import java.io.Serializable;
import lombok.Data;
import lombok.EqualsAndHashCode;
import lombok.NoArgsConstructor;
import org.grad.secom.core.models.SummaryObject;

import static com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL;

// PISAC (spec-004 V11-07): item SummaryObject sin propiedades nulas cuando info_description o info_size se omiten
@EqualsAndHashCode(callSuper = true)
@Data
@NoArgsConstructor
@JsonInclude(NON_NULL)
public class SummaryObjectDto extends SummaryObject implements Serializable {
    @Serial
    private static final long serialVersionUID = 2948172635491028374L;
}
