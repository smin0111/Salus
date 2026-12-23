package com.salus.healthytable.domain;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.*;

class HealthProfileListConverterTest {
    private final HealthProfileListConverter converter = new HealthProfileListConverter();

    @Test
    void rejectsPartialOrCoercedDataAndCanReadAValidRetry() {
        for (String value : List.of("null", "{}", "[1]", "[true]", "[\"우유\",null]",
                "[\"우유\",\" \"]", "[[]]", "[] []", "[", "")) {
            assertThatThrownBy(() -> converter.convertToEntityAttribute(value))
                    .isInstanceOf(IllegalStateException.class).hasMessageNotContaining("우유");
        }
        assertThat(converter.convertToEntityAttribute(null)).isNull();
        assertThat(converter.convertToEntityAttribute("[]")).isEmpty();
        assertThat(converter.convertToEntityAttribute("[\"먹태\",\"우유\"]")).containsExactly("먹태", "우유");
    }
}
