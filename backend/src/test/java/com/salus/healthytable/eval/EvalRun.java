package com.salus.healthytable.eval;

import java.util.List;

import com.salus.healthytable.service.GeneratedRecipeDraft;

/** 한 번의 모델 호출과 한 케이스 실행에서 관측한 값들. 해석 없이 측정치만 담는다. */
public final class EvalRun {

    private EvalRun() {
    }

    /**
     * HTTP 호출 하나에서 측정한 값.
     *
     * @param rawOutput   모델 응답 본문 원문({@code message.content}). 가공하지 않는다
     * @param thinking    모델이 별도 필드로 돌려준 추론 블록. 없으면 빈 문자열
     * @param rawEnvelope Ollama 응답 전체 원문(JSON). 토큰 수·done_reason의 출처
     */
    public record Telemetry(
            String failureCode,
            String failureMessage,
            long latencyMs,
            boolean timeout,
            String rawOutput,
            String thinking,
            String rawEnvelope,
            Integer promptTokens,
            Integer completionTokens,
            String doneReason) {

        // 관측값 없이 지연 시간만 있는 telemetry를 만듭니다.
        public static Telemetry empty(long latencyMs) {
            return new Telemetry(null, null, latencyMs, false, "", "", "", null, null, null);
        }
    }

    /** 구조화 레시피 호출 1회. 실패하면 {@code draft}가 null이고 telemetry에 실패 코드가 담긴다. */
    public record RecipeCall(GeneratedRecipeDraft draft, Telemetry telemetry) {

        public boolean succeeded() {
            return draft != null;
        }
    }

    /**
     * 케이스 하나의 레시피 실행 전체. 프로덕션과 동일하게 repair는 최대 1회다.
     *
     * @param repair 재호출하지 않았으면 null
     */
    public record RecipeRun(
            RecipeCall first,
            RecipeCall repair,
            RecipeCall fallback,
            boolean firstDraftValid,
            boolean repairPassed,
            boolean fallbackPassed) {

        // 폴백 모델을 쓰지 않는 기존 호출부를 위한 보조 생성자입니다.
        public RecipeRun(RecipeCall first, RecipeCall repair, boolean firstDraftValid, boolean repairPassed) {
            this(first, repair, null, firstDraftValid, repairPassed, false);
        }

        // 마지막으로 실행한 호출이 최종 결과입니다. 폴백 > repair > 최초 순입니다.
        public RecipeCall finalCall() {
            if (fallback != null) {
                return fallback;
            }
            return repair == null ? first : repair;
        }

        public boolean repairAttempted() {
            return repair != null;
        }

        public boolean fallbackAttempted() {
            return fallback != null;
        }

        public long totalLatencyMs() {
            return first.telemetry().latencyMs()
                    + (repair == null ? 0 : repair.telemetry().latencyMs())
                    + (fallback == null ? 0 : fallback.telemetry().latencyMs());
        }

        /**
         * 운영 RecipeGenerationCoordinator의 단계 한도로 보면 넘었는지 설명한다. 넘지 않았으면 null.
         * 운영은 첫 생성과 fallback에 initial 한도, repair에 repair 한도, 그리고 전체 한도를 함께 적용한다.
         */
        public String productionBudgetOverrun(StageBudgets budgets) {
            if (budgets == null) {
                return null;
            }
            List<String> over = new java.util.ArrayList<>();
            addOverrun(over, "첫 생성", first.telemetry().latencyMs(), budgets.initialSeconds());
            if (repair != null) {
                addOverrun(over, "repair", repair.telemetry().latencyMs(), budgets.repairSeconds());
            }
            if (fallback != null) {
                addOverrun(over, "fallback", fallback.telemetry().latencyMs(), budgets.initialSeconds());
            }
            addOverrun(over, "전체", totalLatencyMs(), budgets.totalSeconds());
            return over.isEmpty() ? null : String.join(", ", over);
        }

        private static void addOverrun(List<String> over, String stage, long latencyMs, long limitSeconds) {
            if (latencyMs > limitSeconds * 1000) {
                over.add(stage + " " + String.format(java.util.Locale.ROOT, "%.3f", latencyMs / 1000.0)
                        + "초>" + limitSeconds + "초");
            }
        }

        // 최종 호출이 시간 초과로 끝났는지 여부
        public boolean timedOut() {
            return first.telemetry().timeout()
                    || (repair != null && repair.telemetry().timeout())
                    || (fallback != null && fallback.telemetry().timeout());
        }
    }

    /** 채팅 호출 1회. */
    public record ChatCall(String reply, Telemetry telemetry) {
    }

    /** 운영 레시피 생성 단계 한도(초). recipe.generation.*-timeout-seconds와 같은 값. */
    public record StageBudgets(long initialSeconds, long repairSeconds, long totalSeconds) {
        // 운영 코디네이터처럼 각 한도를 최소 1초로 봅니다.
        public StageBudgets {
            initialSeconds = Math.max(1, initialSeconds);
            repairSeconds = Math.max(1, repairSeconds);
            totalSeconds = Math.max(1, totalSeconds);
        }
    }
}
