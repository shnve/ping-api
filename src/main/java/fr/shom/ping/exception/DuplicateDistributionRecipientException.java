package fr.shom.ping.exception;

import java.io.Serial;
import lombok.Getter;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ResponseStatus;

// PISAC (spec-009): conflicto 409 controlado cuando ya existe un destinatario con el mismo correo electronico
@Getter
@ResponseStatus(HttpStatus.CONFLICT)
public class DuplicateDistributionRecipientException extends RuntimeException {

    @Serial
    private static final long serialVersionUID = -3918274651092837412L;

    public static final String ERROR_CODE = "distribution.recipient.email-already-exists";

    private final String code;

    public DuplicateDistributionRecipientException() {
        super(ERROR_CODE);
        this.code = ERROR_CODE;
    }
}
