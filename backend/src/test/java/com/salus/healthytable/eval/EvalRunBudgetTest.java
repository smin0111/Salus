package com.salus.healthytable.eval;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class EvalRunBudgetTest {

    private static final EvalRun.StageBudgets BUDGETS = new EvalRun.StageBudgets(120, 65, 200);

    private static EvalRun.RecipeCall call(long latencyMs) {
        return new EvalRun.RecipeCall(null,
                new EvalRun.Telemetry(null, null, latencyMs, false, "", "", "", null, null, null));
    }

    @Test
    void withinProductionStageBudgetsIsNull() {
        EvalRun.RecipeRun run = new EvalRun.RecipeRun(call(77_000), call(54_000), null, false, true, false);

        assertThat(run.productionBudgetOverrun(BUDGETS)).isNull();
        assertThat(run.productionBudgetOverrun(null)).isNull();
    }

    @Test
    void reportsEachExceededStage() {
        EvalRun.RecipeRun slowRepair = new EvalRun.RecipeRun(call(102_000), call(75_000), null, false, true, false);
        EvalRun.RecipeRun slowAll = new EvalRun.RecipeRun(call(125_000), call(89_000), null, false, true, false);

        assertThat(slowRepair.productionBudgetOverrun(BUDGETS)).isEqualTo("repair 75.000초>65초");
        assertThat(slowAll.productionBudgetOverrun(BUDGETS))
                .isEqualTo("첫 생성 125.000초>120초, repair 89.000초>65초, 전체 214.000초>200초");
    }

    @Test
    void fallbackUsesInitialBudgetAndBoundariesAreExact() {
        EvalRun.RecipeRun fallbackOnly = new EvalRun.RecipeRun(call(30_000), call(20_000), call(130_000), false, false, true);
        EvalRun.RecipeRun justOver = new EvalRun.RecipeRun(call(50_000), call(65_001), null, false, true, false);
        EvalRun.RecipeRun exact = new EvalRun.RecipeRun(call(50_000), call(65_000), null, false, true, false);

        assertThat(fallbackOnly.productionBudgetOverrun(BUDGETS)).isEqualTo("fallback 130.000초>120초");
        assertThat(justOver.productionBudgetOverrun(BUDGETS)).isEqualTo("repair 65.001초>65초");
        assertThat(exact.productionBudgetOverrun(BUDGETS)).isNull();
    }

    @Test
    void nonPositiveBudgetsAreClampedToOneSecondLikeProduction() {
        EvalRun.StageBudgets zero = new EvalRun.StageBudgets(0, -5, 0);
        EvalRun.RecipeRun quick = new EvalRun.RecipeRun(call(500), null, null, true, false, false);

        assertThat(zero.initialSeconds()).isEqualTo(1);
        assertThat(zero.repairSeconds()).isEqualTo(1);
        assertThat(quick.productionBudgetOverrun(zero)).isNull();
    }
}
