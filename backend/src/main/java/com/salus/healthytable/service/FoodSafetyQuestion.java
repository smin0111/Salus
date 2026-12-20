package com.salus.healthytable.service;

import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Separates consumption and interaction questions from requests to make a dish. */
record FoodSafetyQuestion(Kind kind, String foodPhrase, String foodName, String declaredMedication) {

    enum Kind { CONSUMPTION, MEDICATION_INTERACTION }

    private static final String PERMISSION_OUTCOME =
            "(?:안\\s*)?(?:돼|될|되(?:나요|나|니|는지|겠|(?=\\s|[?？.!]|$))|괜찮|안전|위험|문제\\s*없)";
    private static final Pattern PERMISSION = Pattern.compile(
            "(?:먹어|마셔|먹여|드셔|섭취해)도\\s*(?:" + PERMISSION_OUTCOME + "|(?=[?？]|$))"
                    + "|(?:먹으면|마시면|먹이면|드시면|섭취하면)\\s*" + PERMISSION_OUTCOME
                    + "|먹을\\s*수\\s*있(?:어|나|을까|나요)");
    // "혈압약이랑", "갑상선약 먹는 중", "와파린 먹는데"처럼 '복용'이나 띄어 쓴 '약' 없이 말하는 복용약도 봅니다
    // (2026-12-16 경로 판정 세트: 복용약 질문 10개 중 7개가 일반 섭취 질문·일반 대화로 감).
    // 붙여 쓴 '~약'은 알려진 약 종류만 봅니다. 아무 '~약'이나 받으면 곤약·약과 같은 음식까지 약이 됩니다.
    // 뒤에는 조사나 한글이 아닌 글자(공백·쉼표 등)가 와야 합니다("혈압약, 바나나").
    private static final Pattern MEDICATION_CONTEXT = Pattern.compile(
            "복용|상호\\s*작용|(?:^|\\s)약(?:이?랑|하고|과|을|은|도|\\s|$)"
                    + "|(?:혈압|당뇨|고지혈증?|콜레스테롤|갑상선|감기|두통|소화|위장|변비|설사|수면|우울증?|진통|해열|소염|알레르기|비염"
                    + "|천식|피부|여드름|탈모|피임|항암|심장|통풍|관절|골다공증|빈혈|신경|정신과|처방|한)약"
                    + "(?=이|랑|하고|과|을|은|도|만|먹|인|[^가-힣]|$)"
                    + "|진통제|해열제|소염제|항생제|항응고제|항혈소판제|수면제|항우울제|제산제|스테로이드|인슐린"
                    + "|와파린|아스피린|타이레놀|아세트아미노펜|이부프로펜|메트포르민|레보티록신|신지로이드|[가-힣]*스타틴");
    // "된장찌개에 양파 넣어도 괜찮아? 레시피 알려줘"처럼 조리를 묻는 문장은 주의 표현이 있어도 상호작용 질문으로 가로채지 않습니다.
    private static final Pattern SENTENCE_BREAK = Pattern.compile("[?？.!。]+");
    private static final Pattern COOKING_REQUEST = Pattern.compile(
            "레시피|조리법|만드는|만들어|끓이는|넣어도|넣으면|넣을까|요리해");
    // 복용약 맥락에서 "괜찮아?", "피해야 해?"처럼 '먹어도'가 없는 질문도 상호작용 질문으로 봅니다.
    private static final Pattern MEDICATION_CAUTION = Pattern.compile(
            "괜찮(?:아|을까|나|나요|은가|은지|습니까)|피해야|조심해야|안\\s*되는\\s*(?:음식|거|것)|먹으면\\s*안");
    private static final Pattern MEDICATION_DECLARATION = Pattern.compile(
            "^(?:(?:나|나는|저|저는|제가)\\s+)?([\\p{L}\\p{N}-]{2,60})\\s+복용\\s*중(?:인데|이지만|이고)\\s+");
    private static final Pattern INTERACTION = Pattern.compile(
            "상호\\s*작용|(?:같이|함께)\\s*(?:먹|마시|마셔|복용|섭취|드셔|드시면)");
    // Keep lists of foods intact, including lists separated by commas.
    private static final Pattern CLAUSE_BREAK = Pattern.compile("(?:인데|는데|은데|지만|있고|\\.)\\s+");
    private static final Pattern TRAILING_PARTICLE = Pattern.compile("(?:은|는|을|를|도|만)$");
    private static final Pattern SINGLE_FOOD = Pattern.compile("[\\p{L}\\p{N}-]+");
    private static final Pattern JOINED_TERMS = Pattern.compile("[가-힣]+(?:이랑|랑|하고)[가-힣]+");

    boolean canUseProfileMedication() {
        return kind == Kind.CONSUMPTION && SINGLE_FOOD.matcher(foodName).matches()
                && !JOINED_TERMS.matcher(foodName).find();
    }

    static Optional<FoodSafetyQuestion> parse(String message) {
        if (message == null || message.isBlank()) {
            return Optional.empty();
        }
        boolean medicationContext = MEDICATION_CONTEXT.matcher(message).find();
        Matcher permission = PERMISSION.matcher(message);
        if (permission.find()) {
            String beforeQuestion = message.substring(0, permission.start()).strip();
            String[] clauses = CLAUSE_BREAK.split(beforeQuestion, -1);
            String phrase = clauses[clauses.length - 1].strip();
            String name = TRAILING_PARTICLE.matcher(phrase).replaceAll("").strip();
            return Optional.of(new FoodSafetyQuestion(
                    medicationContext ? Kind.MEDICATION_INTERACTION : Kind.CONSUMPTION,
                    phrase.isBlank() ? message : phrase, name, declaredMedication(beforeQuestion)));
        }
        if (medicationContext && (INTERACTION.matcher(message).find() || hasMedicationCautionQuestion(message))) {
            return Optional.of(new FoodSafetyQuestion(Kind.MEDICATION_INTERACTION, message, "", ""));
        }
        return Optional.empty();
    }

    // 주의 표현이 있는 문장에 조리 요청이 없을 때만 상호작용 질문입니다. 다른 문장에 덧붙인 레시피 요청은 주의 질문을 가리지 않습니다.
    private static boolean hasMedicationCautionQuestion(String message) {
        for (String sentence : SENTENCE_BREAK.split(message)) {
            if (MEDICATION_CAUTION.matcher(sentence).find() && !COOKING_REQUEST.matcher(sentence).find()) {
                return true;
            }
        }
        return false;
    }

    private static String declaredMedication(String prefix) {
        Matcher declaration = MEDICATION_DECLARATION.matcher(prefix);
        if (!declaration.find()) {
            return "";
        }
        String name = declaration.group(1);
        return "약을".equals(name) ? "" : name;
    }
}
