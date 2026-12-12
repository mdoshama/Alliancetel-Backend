package com.example.schedulingsoftware.common;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** Names are shown with a capital first letter, however they were typed. */
class PersonNameTest {

    @Test
    void everyWordStartsWithACapital() {
        assertThat(InputRules.personName("maria")).isEqualTo("Maria");
        assertThat(InputRules.personName("GARCIA")).isEqualTo("Garcia");
        assertThat(InputRules.personName("  mary   ann ")).isEqualTo("Mary Ann");
        assertThat(InputRules.personName("de la cruz")).isEqualTo("De La Cruz");
        assertThat(InputRules.personName("anne-marie")).isEqualTo("Anne-Marie");
        assertThat(InputRules.personName("o'brien")).isEqualTo("O'Brien");
        assertThat(InputRules.personName("O\u2019BRIEN")).isEqualTo("O\u2019Brien");
        assertThat(InputRules.personName("josé")).isEqualTo("José");
        assertThat(InputRules.personName("j.")).isEqualTo("J.");
    }

    @Test
    void namesWrittenInMixedCaseKeepTheirCapitals() {
        assertThat(InputRules.personName("McDonald")).isEqualTo("McDonald");
        assertThat(InputRules.personName("deShawn")).isEqualTo("DeShawn");
        assertThat(InputRules.personName("Maria Garcia")).isEqualTo("Maria Garcia");
    }

    @Test
    void blankStaysEmpty() {
        assertThat(InputRules.personName(null)).isNull();
        assertThat(InputRules.personName("   ")).isNull();
    }
}
