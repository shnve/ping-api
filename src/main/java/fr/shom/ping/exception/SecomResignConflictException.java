package fr.shom.ping.exception;

// PISAC (spec-005 D-4): excepcion lanzada cuando ya existe una re-firma masiva S-124 en ejecucion (HTTP 409 Conflict)
public class SecomResignConflictException extends RuntimeException {

    public static final String ERROR_CODE = "secom.resign.already-in-progress";

    private final String code;

    public SecomResignConflictException() {
        this(ERROR_CODE);
    }

    public SecomResignConflictException(String code) {
        super(code);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
