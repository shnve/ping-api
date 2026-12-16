package fr.shom.ping.exception;

// PISAC (spec-005 V11-09): fallo controlado en pre-flight del almacen criptografico sin exponer rutas ni secretos al cliente HTTP
public class SecomKeystoreUnavailableException extends RuntimeException {

    public static final String CODE_UNAVAILABLE = "secom.keystore.unavailable";
    public static final String CODE_INVALID_CONFIGURATION = "secom.keystore.invalid-configuration";

    private final String code;

    public SecomKeystoreUnavailableException(String code, Throwable cause) {
        super(code, cause);
        this.code = code;
    }

    public SecomKeystoreUnavailableException(String code) {
        super(code);
        this.code = code;
    }

    public String getCode() {
        return code;
    }
}
