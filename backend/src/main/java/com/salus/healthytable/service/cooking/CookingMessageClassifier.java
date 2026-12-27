package com.salus.healthytable.service.cooking;

import java.util.Optional;

/**
 * 메시지가 무슨 말인지 고릅니다. 낱말 목록으로 가르면 "전자레인지 돌리면 되지?"는 놓치고 "며칠 전에 알려준 찌개"는
 * 보관 질문으로 잡았습니다(2026-12-27 검토). 낱말 규칙(CookingQuestion)은 모델을 쓸 수 없을 때만 대신 씁니다.
 */
interface CookingMessageClassifier {

    enum Kind {
        /** 무언가 먹은 뒤 몸에 이상이 생겼다는 말 */
        ILL,
        /** 식품을 어떻게 다뤄야 안전한지 묻는 말. 근거가 없으면 지어내지 않고 보류합니다. */
        FOOD_SAFETY,
        OTHER
    }

    /** @return 모델을 쓸 수 없으면 빈 Optional */
    Optional<Kind> classify(String message);
}
