package com.salus.healthytable.service;

import com.salus.healthytable.dto.ChatDto;

import java.util.List;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

final class ChatTextPreview {
    // GENERAL_CHAT is also the classifier's fallback for unrecognized recipe and health questions.
    private static final Pattern SOCIAL_OR_APP_HELP = Pattern.compile(
            "^(?:안녕(?:하세요|하십니까)?|반가워(?:요)?|고마워(?:요)?|감사(?:해요|합니다)|"
                    + "(?:너는|넌)\\s*누구(?:야|예요|인가요)|"
                    + "(?:살루스|salus|이 앱|이 서비스)(?:는|에서)?\\s*(?:뭘 할 수 있나요|어떤 기능이 있나요|소개해 줘))[.!?。！？\\s]*$",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern INSTRUCTION_LIKE = Pattern.compile(
            "[0-9#\\[\\]<>\\n]|재료|알레르기|복용|투약|조리법|만드는 법|"
                    + "썰[어고]|넣[어고으]|볶[아고으]|굽[고기]|구워|끓[여이고]|삶[아고으]|섭취");
    private static final Pattern SENTENCE_END = Pattern.compile("[.!?。！？]+(?=\\s|$)");

    private final Predicate<String> recipeLike;
    private final Consumer<String> onDelta;
    private int emitted;
    private boolean blocked;

    ChatTextPreview(Predicate<String> recipeLike, Consumer<String> onDelta) {
        this.recipeLike = recipeLike;
        this.onDelta = onDelta;
    }

    static boolean isEligible(String currentText, List<ChatDto.Message> history) {
        return isSocialOrAppHelp(currentText)
                && (history == null || history.stream().allMatch(message -> message != null
                && message.getContent() != null
                && ("user".equals(message.getRole()) ? isSocialOrAppHelp(message.getContent())
                        : !INSTRUCTION_LIKE.matcher(message.getContent()).find())));
    }

    private static boolean isSocialOrAppHelp(String text) {
        return text != null && SOCIAL_OR_APP_HELP.matcher(text.strip()).matches();
    }

    void accept(String accumulated) {
        if (blocked) return;
        if (INSTRUCTION_LIKE.matcher(accumulated).find() || recipeLike.test(accumulated)) {
            blocked = true;
            return;
        }
        var ends = SENTENCE_END.matcher(accumulated);
        int end = emitted;
        while (ends.find()) end = ends.end();
        if (end > emitted) {
            onDelta.accept(accumulated.substring(emitted, end));
            emitted = end;
        }
    }
}
