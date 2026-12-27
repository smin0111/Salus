package com.salus.healthytable.domain;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.Converter;

import java.util.ArrayList;
import java.util.List;

/** SQL NULL은 미입력이다. 손상된 JSON은 빈 목록으로 해석하지 않는다. */
@Converter
public class HealthProfileListConverter extends JsonStringListConverter {
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    @Override
    public List<String> convertToEntityAttribute(String data) {
        if (data == null) return null;
        try {
            var items = JSON.readTree(data);
            if (!items.isArray()) throw invalid();
            var result = new ArrayList<String>();
            for (var item : items) {
                if (!item.isTextual() || item.textValue().isBlank()) throw invalid();
                result.add(item.textValue());
            }
            return result;
        } catch (JsonProcessingException ignored) {
            throw invalid();
        }
    }

    private static IllegalStateException invalid() {
        return new IllegalStateException("건강정보 목록을 읽을 수 없습니다.");
    }
}
