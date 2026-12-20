package com.salus.healthytable.dto;

/**
 * 간식 항목 단위 추가·수정·삭제 요청입니다(/api/meallogs/{date}/snacks).
 * 하루 간식은 meal_log.snacks JSON 배열에 그대로 두고, 서버가 회원 잠금 안에서 한 항목만 바꿉니다.
 */
public final class MealSnackDto {

    private MealSnackDto() {
    }

    /**
     * 간식 하나 추가. requestId는 클라이언트가 만든 요청 번호로, 응답이 끊겨 다시 보내도 한 번만 추가됩니다.
     */
    public record AddRequest(String name, String requestId) {
    }

    /**
     * 간식 하나 수정(name 필요) 또는 삭제(name 무시).
     * expectedId가 있는 항목(새 형식)은 id·이름으로, id가 없는 예전 항목은 클라이언트가 받은 그날 간식 목록 전체(expectedSnacks, JSON)로
     * 그사이 목록이 바뀌지 않았는지 확인합니다. 이름만 비교하면 같은 이름을 지웠다 다시 넣은 변경을 놓치기 때문입니다.
     */
    public record ChangeRequest(String name, String expectedId, String expectedName, String expectedSnacks) {
    }
}
