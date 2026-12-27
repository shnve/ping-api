package fr.shom.ping.validation;

import java.util.regex.Pattern;
import jakarta.validation.ConstraintValidator;
import jakarta.validation.ConstraintValidatorContext;

// PISAC (spec-002 V11-15): misma regla que ping-web (password-policy.ts) y Keycloak (keycloak-seguridad-sesion.sh).
// Caracteres especiales permitidos: ! @ # $ % ^ & * ( ) - _ = + . , ?
public class ValidPasswordValidator implements ConstraintValidator<ValidPassword, String> {

    protected static final String FIELD_ERROR_MESSAGE = "validation.password.policy-not-met";

    private static final Pattern PASSWORD_PATTERN = Pattern.compile(
        "^(?=.*[a-z])(?=.*[A-Z])(?=.*\\d)(?=.*[!@#$%^&*\\x28\\x29_=+.,?-])[A-Za-z0-9!@#$%^&*\\x28\\x29_=+.,?-]{10,128}$");

    @Override
    public boolean isValid(String value, ConstraintValidatorContext context) {
        // La presencia se valida con @NotEmpty; aqui solo se evalua el contenido cuando existe.
        return value == null || PASSWORD_PATTERN.matcher(value).matches();
    }
}
