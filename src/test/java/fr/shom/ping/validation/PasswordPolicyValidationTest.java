package fr.shom.ping.validation;

import jakarta.validation.Validation;
import jakarta.validation.Validator;
import jakarta.validation.ValidatorFactory;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import fr.shom.ping.model.dto.UpdatePasswordDto;

import static org.assertj.core.api.Assertions.assertThat;

// PISAC (spec-002 V11-15): lista blanca cerrada de 17 caracteres especiales, bordes 10..128 y clases obligatorias
class PasswordPolicyValidationTest {

    private static ValidatorFactory factory;
    private static Validator validator;

    @BeforeAll
    static void setUp() {
        factory = Validation.buildDefaultValidatorFactory();
        validator = factory.getValidator();
    }

    @AfterAll
    static void tearDown() {
        factory.close();
    }

    private static boolean valid(String password) {
        return validator.validate(new UpdatePasswordDto(password)).isEmpty();
    }

    @Test
    void acceptsEachOfTheSeventeenAllowedSpecialCharacters() {
        final String allowed = "!@#$%^&*()-_=+.,?";
        assertThat(allowed).hasSize(17);
        for (char c : allowed.toCharArray()) {
            assertThat(valid("Abcdefgh1" + c)).as("caracter '%s'", c).isTrue();
        }
    }

    @Test
    void rejectsSlashBackslashAndOtherForbiddenSymbols() {
        for (String forbidden : new String[]{"/", "\\", " ", "\"", "'", "<", ">", ";", "|", "\u00f1", "~", "`", "[", "{"}) {
            assertThat(valid("Abcdefg1!" + forbidden)).as("caracter '%s'", forbidden).isFalse();
        }
    }

    @Test
    void enforcesLengthBoundaries() {
        assertThat(valid("Aa1!" + "b".repeat(5))).isFalse();   // 9
        assertThat(valid("Aa1!" + "b".repeat(6))).isTrue();    // 10
        assertThat(valid("Test1177$$")).isTrue();              // 10 con repeticiones permitidas
        assertThat(valid("Aa1!" + "b".repeat(124))).isTrue();  // 128
        assertThat(valid("Aa1!" + "b".repeat(125))).isFalse(); // 129
    }

    @Test
    void requiresLowercaseUppercaseDigitAndSpecial() {
        assertThat(valid("ABCDEFGH1!")).isFalse();
        assertThat(valid("abcdefgh1!")).isFalse();
        assertThat(valid("Abcdefghi!")).isFalse();
        assertThat(valid("Abcdefgh12")).isFalse();
    }
}
