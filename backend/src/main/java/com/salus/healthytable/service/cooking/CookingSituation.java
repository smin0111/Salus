package com.salus.healthytable.service.cooking;

import java.util.Optional;

/**
 * 묻는 식품이 어떤 상황인지. 식품이 같아도 상황이 다르면 답이 되지 않는 문장(초록색으로 변한 감자에 '감자 보관')을 거르는 데 씁니다.
 *
 * @param cookedDish 이미 조리가 끝난 음식이면 true. 회·두부·반죽에 '조리된 음식' 문장이 붙는 것을 막습니다.
 */
record CookingSituation(State state, boolean cookedDish) {

    enum State {
        /** 곰팡이·싹·변색·냄새·깨짐처럼 식품에 이상이 보임 */
        ABNORMAL,
        /** 기한이나 날짜가 지났거나 이미 오래 보관함 */
        OLD,
        /** 냉장고 밖에 여러 시간 둠 */
        LEFT_OUT,
        /** 덜 익음 */
        UNDERCOOKED,
        /** 날로 먹음 */
        RAW,
        /** 그 밖에 다루는 방법·기간·온도를 물음 */
        METHOD
    }

    interface Reader {
        /** @return 모델을 쓸 수 없으면 빈 값 */
        Optional<CookingSituation> read(String question);
    }
}
