package com.salus.healthytable.service;

import com.salus.healthytable.domain.ChatSession;
import com.salus.healthytable.domain.RecipeCookingFeedback;
import com.salus.healthytable.dto.ChatDto;
import com.salus.healthytable.repository.RecipeCookingFeedbackRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

@Component
@RequiredArgsConstructor
class RecipeCookingFeedbackWriter {
    private final ChatSessionService messages;
    private final RecipeCookingFeedbackRepository feedback;

    @Transactional
    public Long save(ChatSession session, String text, String reply, RecipeCookingFeedback record) {
        record.setMessageId(messages.saveMessage(session, "user", text));
        record.setReplyMessageId(messages.saveMessage(session, "model", reply));
        feedback.save(record);
        return record.getMessageId();
    }

    @Transactional
    public String confirm(ChatSession session, Long messageId, ChatDto.CookingFeedbackChoice choice) {
        var proposal = feedback.lockOwned(session.getUserId(), session.getId(), messageId)
                .orElseThrow(() -> new IllegalArgumentException("이 대화에서 저장 후보를 찾지 못했어요."));
        if (proposal.isConfirmed()) {
            return "이미 저장한 변경이에요.";
        }
        if (proposal.getCookedOn() == null && (choice == ChatDto.CookingFeedbackChoice.COOKED
                || choice == ChatDto.CookingFeedbackChoice.BOTH)) {
            throw new IllegalArgumentException("이 변경은 요리에 대한 선호로 저장할 수 있어요. 직접 해 드셨다면 요리한 날짜와 변경 내용을 알려 주세요.");
        }
        String reply;
        if (choice == ChatDto.CookingFeedbackChoice.DISCARD) {
            feedback.delete(proposal);
            reply = "저장 후보를 지웠어요.";
        } else {
            if (choice == ChatDto.CookingFeedbackChoice.PREFERRED) {
                proposal.setCookedOn(null);
            }
            proposal.setPreferred(choice != ChatDto.CookingFeedbackChoice.COOKED);
            proposal.setConfirmed(true);
            reply = switch (choice) {
                case COOKED -> "조리 기록에 저장했어요.";
                case PREFERRED -> "이 요리에 대한 선호를 저장했어요.";
                case BOTH -> "조리 기록과 이 요리에 대한 선호를 모두 저장했어요.";
                case DISCARD -> throw new IllegalStateException();
            };
        }
        messages.saveMessage(session, "model", reply);
        return reply;
    }

    @Transactional
    public boolean confirmServings(Long messageId, int servings) {
        return feedback.confirmServings(messageId, servings) == 1;
    }
}
