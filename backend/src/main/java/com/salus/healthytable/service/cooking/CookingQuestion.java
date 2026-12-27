package com.salus.healthytable.service.cooking;

import java.util.List;
import java.util.regex.Pattern;

/**
 * 모델을 쓸 수 없을 때 대신 쓰는 낱말 규칙과, 고른 문장이 묻는 일과 맞는지 보는 규칙입니다. 평소 메시지 종류는
 * CookingMessageClassifier가 정하므로 놓친 말이 나와도 여기에 낱말을 더하지 말고 분류 지시문이나 평가 세트부터 봅니다.
 * 보관·해동·세척·익힘·독성처럼 틀리면 건강에 해가 될 수 있는 질문인지, 고른 문장이 묻는 일과 맞는지를 글자로 판정합니다.
 * 식품 이름은 코드에 두지 않습니다. 여기서 보는 것은 '무엇을 하려는지'(씻기, 보관하기, 녹이기)뿐입니다.
 */
final class CookingQuestion {

    // 식품을 다루는 일을 묻는 말. "냉장고에 있는 감자"처럼 재료가 어디 있는지만 말한 문장은 넣지 않습니다.
    private static final Pattern HANDLING = Pattern.compile(
            "보관|해동|농약|세척|식중독|세균|재가열|곰팡이|교차\\s*오염"
                    + "|(?:상온|실온|베란다|트렁크|냉장고|냉장실|냉동실|김치냉장고)(?:에서?|에다)?\\s*(?:둬|두|놔|놓|넣)"
                    + "|(?:얼려|얼리|얼려도|녹이|녹여)|다시\\s*(?:데워|데우|얼)"
                    + "|(?:냉장|냉동)\\s*(?:해도|하면|몇|며칠|온도)|냉장고\\s*(?:(?:적정\\s*)?온도|어느|어디|몇)"
                    + "|며칠|몇\\s*일|몇\\s*시간\\s*(?:까지|이나|보관|둬|두|지나|지났)|유통기한|소비기한|상했|상한\\s|상하기|밤새"
                    + "|씻(?!은\\s*듯)|(?:속|중심|내부|위험)\\s*온도|몇\\s*도(?:까지|로|에서|를|\\s*넘|가)?\\s*(?:익|넘|안전|맞춰|제일|이상)"
                    + "|독버섯|독초|독성|독소|(?:^|\\s)독(?:은|이|을|도)\\s|야생\\s*버섯|딴\\s*버섯|캐서|채취|날로|생으로|식용\\s*(?:버섯|나물|이|인|으로)|덜\\s*익"
                    + "|손.{0,6}씻|도마");
    private static final Pattern ASKING = Pattern.compile(
            "[?？]|어떻게|어떡|며칠|몇\\s|왜\\s|이유|방법|[가-힣]법(?:\\s|$|좀)|돼|되나|될까|괜찮|ㄱㅊ|됨|가능|해야|할까|알려|뭐야|인가");
    // 요리를 골라 달라거나 만들어 달라는 말은 재료 상태를 말해도 이 경로가 아닙니다("상온에 둔 두부로 뭐 해 먹지").
    private static final Pattern DISH_REQUEST = Pattern.compile(
            "레시피|추천|메뉴|반찬\\s*(?:좀\\s*)?(?:알려|해\\s*줘)|만들어\\s*(?:줘|주|먹)|만들\\s*(?:수|까|만한)|만드는\\s*(?:법|방법)|뭐\\s*(?:해|먹)|해\\s*먹|요리\\s*(?:알려|해줘|뭐)");
    // 앞에서 말한 것을 가리키는 말은 무엇을 묻는지 이 문장만으로 알 수 없어 '자료 없음'이라고 답하지 않습니다.
    private static final Pattern REFERENCE = Pattern.compile("(?:^|\\s)(?:이거|그거|저거|이건|그건|이것|그것|이\\s*레시피|그\\s*레시피|위\\s*레시피|위에\\s*(?:말|알려|나온|적)|아까|방금)");
    private static final Pattern ILLNESS = Pattern.compile("아프|아파|아픈|토하|토할|토했|토해|구토|설사|복통|어지럽|어지러|메스꺼|울렁|호흡\\s*곤란|숨이\\s*(?:차|막|가|안|잘)|숨\\s*쉬|숨을\\s*(?:못|쉬)|오한|식은땀|마비|의식[이을]|혈변"
                    + "|(?:입술|얼굴|혀|목|눈)(?:이|가|도)?\\s*(?:붓|부어|부었)|두드러기|열이\\s*나|중독됐|중독된");
    private static final Pattern EATING = Pattern.compile("먹|마시|마셔|마셨|마신|드시|드신|드셨|드셔|섭취|삼키|삼켰");
    // 무언가 먹은 뒤에 아프다는 말. 보관·식중독 같은 말이 없어도 병원 안내를 놓치지 않으려고 따로 봅니다.
    // 약을 먹고 아프다는 말은 식중독 안내와 맞지 않아 뺍니다.
    private static final Pattern ILL_AFTER_EATING = Pattern.compile(
            "(?<!약\\s{0,2}|약을\\s{0,2})(?:먹|마시|마셨)(?:고|었|은|으니|자마자|는데|더니|어서)?.{0,60}?(?:" + ILLNESS.pattern() + ")");
    private static final Pattern MEDICAL_HELP = Pattern.compile("병원|응급의료|의료기관");

    // 질문에 앞의 말이 있으면, 고른 문장에는 뒤의 말이 있어야 합니다. 식품만 같고 묻는 일이 다른 문장을 거릅니다
    // (2026-12-27 측정: "양배추 농약은 어떻게 없애?"에 양배추·상추 '보관' 문장, "시금치 데칠 때"에 '보관' 문장을 골랐음).
    private record Aspect(Pattern asked, Pattern stated) {
        Aspect(String asked, String stated) {
            this(Pattern.compile(asked), Pattern.compile(stated));
        }
    }

    private static final List<Aspect> ASPECTS = List.of(
            new Aspect("씻|세척|농약", "씻|세척|농약|헹|소독"),
            new Aspect("해동|녹이|녹여", "해동|녹인"),
            new Aspect("데치|데칠|데쳐|삶", "데치|데쳐|삶|익혀"),
            new Aspect("집게|도마", "도마|조리기구|집게"),
            new Aspect("튀기|튀김|튀길", "튀기|튀김"),
            new Aspect("몇\\s*도|온도", "\\d\\s*(?:도|℃)"),
            new Aspect("며칠|몇\\s*일|얼마나\\s*오래|유통기한|소비기한", "\\d+\\s*(?:~\\s*\\d+\\s*)?(?:일|주|시간)"),
            new Aspect("보관|냉장고에|냉장실에|냉동실에|상온|실온", "보관|저장|냉장|냉동|상온|실온|서늘|둔다|두는|두고"),
            new Aspect("날로\\s|날것|생으로", "날\\s*것|날로|생으로|생채|익혀|익힌|데쳐|가열"),
            new Aspect("싹이|싹\\s*난", "싹"),
            new Aspect("(?:^|\\s)독(?:은|이|을|도)\\s|독성|독소|독버섯", "(?<!식중)독|위해성분|유해물질"));

    private CookingQuestion() {
    }

    /** 근거가 없을 때 지어내지 말고 보류해야 하는 질문인지 봅니다. */
    static boolean asksHandling(String message) {
        return isCandidate(message) && HANDLING.matcher(message).find();
    }

    /** 자료에서 찾아볼 만한 질문인지 봅니다(요리 추천·레시피 요청과 가리키는 말은 뺌). */
    static boolean isCandidate(String message) {
        return message != null && message.length() <= 200 && ASKING.matcher(message).find()
                && !asksForDish(message) && !refersToEarlierMessage(message);
    }

    // "남은 김치찌개 보관 어떻게 해", "생닭 냉장고 어디에 둬"
    private static final Pattern HOW_TO_STORE = Pattern.compile("(?:보관|저장)(?:은|을|은요)?\\s*(?:어떻게|어디|방법|법)"
            + "|(?:어떻게|어디(?:에|다|에다|다가)?)\\s*(?:보관|저장|둬|두는|두면|넣|놔)");

    static boolean asksHowToStore(String message) {
        return HOW_TO_STORE.matcher(message).find();
    }

    static boolean asksForDish(String message) {
        return DISH_REQUEST.matcher(message).find();
    }

    static boolean refersToEarlierMessage(String message) {
        return REFERENCE.matcher(message).find();
    }

    static boolean matchesAspect(String message, String factText) {
        return ASPECTS.stream()
                .filter(aspect -> aspect.asked().matcher(message).find())
                .allMatch(aspect -> aspect.stated().matcher(factText).find());
    }

    /** 원인과 상관없이 바로 119에 연락해야 할 수 있어, 자료 문장과 함께 정해진 안내를 붙입니다. */
    static final String EMERGENCY_NOTICE =
            "숨쉬기 어렵거나, 입술·얼굴·목이 붓거나, 몸이 저리고 힘이 빠지거나, 의식이 흐려지거나, 증상이 심하면 바로 119에 연락하세요.";

    /** 먹었다는 말이 있을 때만 모델에 묻습니다. 모든 메시지마다 묻지 않으려는 넓은 거름이고 판정이 아닙니다. */
    static boolean mentionsEating(String message) {
        return message != null && EATING.matcher(message).find();
    }

    static boolean illAfterEating(String message) {
        return message != null && ILL_AFTER_EATING.matcher(message).find();
    }

    /** 모델을 쓸 수 없을 때 대신 정하는 메시지 종류. 놓치는 말이 많아 평소에는 쓰지 않습니다. */
    static CookingMessageClassifier.Kind kindByWords(String message) {
        if (illAfterEating(message) || asksHandling(message) && ILLNESS.matcher(message).find()) {
            return CookingMessageClassifier.Kind.ILL;
        }
        return asksHandling(message) ? CookingMessageClassifier.Kind.FOOD_SAFETY : CookingMessageClassifier.Kind.OTHER;
    }

    static boolean advisesMedicalHelp(String factText) {
        return MEDICAL_HELP.matcher(factText).find();
    }
}
