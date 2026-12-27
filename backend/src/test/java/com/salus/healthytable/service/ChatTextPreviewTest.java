package com.salus.healthytable.service;

import com.salus.healthytable.dto.ChatDto;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class ChatTextPreviewTest {
    @Test
    void streamsOnlyFinishedSentencesAndStopsBeforeCookingSteps() {
        List<String> deltas = new ArrayList<>();
        var preview = new ChatTextPreview(text -> false, deltas::add);
        preview.accept("안녕하세");
        assertThat(deltas).isEmpty();

        preview.accept("안녕하세요. 반가");
        preview.accept("안녕하세요. 반가워요.");
        assertThat(deltas).containsExactly("안녕하세요.", " 반가워요.");

        preview.accept("안녕하세요. 반가워요. 채소를 볶아요.");
        assertThat(deltas).hasSize(2);
    }

    @Test
    void anAmbiguousRequestOrRecipeHistoryDoesNotOpenThePreviewPath() {
        assertThat(ChatTextPreview.isEligible("안녕하세요!", null)).isTrue();
        assertThat(ChatTextPreview.isEligible("남편이 퇴근하면 뭐 해주지?", List.of())).isFalse();
        assertThat(ChatTextPreview.isEligible("고마워요!", List.of(
                new ChatDto.Message("user", "남은 소스로 뭘 하지?")))).isFalse();
    }
}
