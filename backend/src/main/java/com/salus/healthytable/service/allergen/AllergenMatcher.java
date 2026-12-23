package com.salus.healthytable.service.allergen;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 알레르겐 충돌 판정의 단일 진입점.
 *
 * <p>채팅 경로와 Recipe Agent 경로가 각자 판정 규칙을 갖고 있으면 같은 사용자·같은
 * 요리에 서로 다른 결론이 나온다. 안전 판정은 한 곳에서만 내린다.
 */
@Component
@RequiredArgsConstructor
public class AllergenMatcher {

    private final AllergenDictionary dictionary;

    /**
     * 주어진 텍스트들에서 선언된 알레르기와 충돌하는 항목을 찾는다.
     *
     * @param declaredAllergies 사용자 프로필에 등록된 알레르기 표기
     * @param texts             레시피 제목, 재료, 조리 단계 등 검사 대상
     * @return 충돌한 알레르기 표기 목록. 비어 있으면 충돌 없음
     */
    public List<String> findConflicts(List<String> declaredAllergies, List<String> texts) {
        if (declaredAllergies == null || declaredAllergies.isEmpty()) {
            return List.of();
        }
        List<String> tokens = tokenize(texts);
        if (tokens.isEmpty()) {
            return List.of();
        }
        Set<String> conflicts = new LinkedHashSet<>();
        for (String allergy : declaredAllergies) {
            if (allergy == null || allergy.isBlank()) {
                continue;
            }
            if (matchesAny(dictionary.matchTermsFor(allergy), tokens) || matchesSpacedCompound(allergy, texts)) {
                conflicts.add(allergy.trim());
            }
        }
        return List.copyOf(conflicts);
    }

    /** 텍스트 하나가 특정 알레르기와 충돌하는지 확인한다. */
    public boolean conflicts(String declaredAllergy, String text) {
        return !findConflicts(List.of(declaredAllergy), List.of(text)).isEmpty();
    }

    /**
     * 선언한 알레르기 표기 자체가 텍스트에 등장하는지 확인한다.
     *
     * <p>파생 재료로만 걸린 경우와 구분하기 위해 쓴다. "들깨"처럼 재료명이 그대로
     * 등장하면 그 재료만 빼서 제공할 수 있지만, "우유"가 버터·치즈로만 등장하면
     * 이름을 지운다고 알레르겐이 사라지지 않는다.
     */
    public boolean matchesLiterally(String declaredAllergy, List<String> texts) {
        String term = AllergenDictionary.normalize(declaredAllergy);
        if (term.isBlank()) {
            return false;
        }
        for (String token : tokenize(texts)) {
            if (matches(term, token)) {
                return true;
            }
        }
        return false;
    }

    /**
     * 선언한 알레르기 표기 말고 다른 탐지 용어(파생 재료·별칭)로도 텍스트가 걸리는지 확인한다.
     *
     * <p>표기가 한 번 등장한다고 제거로 해결되는 것이 아니다. 2026-10-09 실측에서 두쫀쿠 단계의 "우유맛스틱" 때문에
     * 우유가 "표기 등장 → 제거 가능"으로 판정되었고, 버터·탈지분유가 남은 레시피가 "우유 제외"로 나갔다.
     * 이 메서드가 true면 표기만 지워서는 알레르겐이 사라지지 않는다.
     */
    public boolean matchesBeyondLiteral(String declaredAllergy, List<String> texts) {
        String literal = AllergenDictionary.normalize(declaredAllergy);
        List<String> tokens = tokenize(texts);
        if (tokens.isEmpty()) {
            return false;
        }
        if (matchesSpacedCompound(declaredAllergy, texts)) {
            return true;
        }
        for (String term : dictionary.matchTermsFor(declaredAllergy)) {
            if (term.isBlank() || term.equals(literal)) {
                continue;
            }
            for (String token : tokens) {
                if (matches(term, token)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 차단 대상은 아니지만 제품에 따라 그 알레르겐이 들어 있을 수 있는 재료 가운데 텍스트에 나온 것입니다
     * (밀 알레르기의 간장·고추장). 성분 표시 확인 안내에만 씁니다.
     */
    /**
     * labelCheck 재료 안내 문장들입니다. 전용 문장(labelCheckNotes)이 있는 재료는 그 문장을, 나머지는 묶어서
     * 일반 문구 하나로 만듭니다. 채팅과 Recipe Agent가 같은 문구를 쓰도록 여기서 만듭니다.
     */
    /** labelCheck 재료의 전용 안내 문장(labelCheckNotes)입니다. 없으면 비어 있습니다. */
    public java.util.Optional<String> labelCheckNote(String declaredAllergy, String term) {
        return dictionary.labelCheckNoteFor(declaredAllergy, term);
    }

    public List<String> labelCheckNotices(String declaredAllergy, List<String> terms) {
        List<String> notices = new java.util.ArrayList<>();
        List<String> generic = new java.util.ArrayList<>();
        for (String term : terms) {
            java.util.Optional<String> note = labelCheckNote(declaredAllergy, term);
            if (note.isPresent()) {
                notices.add(note.get());
            } else {
                generic.add(term);
            }
        }
        if (!generic.isEmpty()) {
            String allergy = declaredAllergy.trim();
            String joined = String.join("·", generic);
            char last = joined.charAt(joined.length() - 1);
            boolean batchim = last >= 0xAC00 && last <= 0xD7A3 && (last - 0xAC00) % 28 != 0;
            notices.add(0, joined + (batchim ? "은" : "는") + " 제품이나 만드는 곳에 따라 " + allergy
                    + " 성분이 들어 있을 수 있어요. 드시기 전에 원재료 표시를 확인해 주세요.");
        }
        return notices;
    }

    public List<String> findLabelCheckTerms(String declaredAllergy, List<String> texts) {
        List<String> tokens = tokenize(texts);
        List<String> found = new java.util.ArrayList<>();
        for (String term : dictionary.labelCheckTermsFor(declaredAllergy)) {
            if (!term.isBlank() && tokens.stream().anyMatch(token -> matches(term, token))) {
                found.add(term);
            }
        }
        return found;
    }

    /**
     * "화이트 초콜릿", "밀크 티"처럼 프로필 전용 복합어를 띄어 쓴 경우입니다. 같은 문장에서 이웃한 두 토큰을 이어 붙여
     * 복합어(profileDerived)와 비교합니다. 다른 용어로 넓히면 "중국 수제비"가 "국수"에 걸리는 식의 오탐이 생겨 복합어에만 씁니다.
     */
    private boolean matchesSpacedCompound(String declaredAllergy, List<String> texts) {
        Set<String> compounds = dictionary.compoundTermsFor(declaredAllergy);
        if (compounds.isEmpty() || texts == null) {
            return false;
        }
        for (String text : texts) {
            if (text == null || text.isBlank()) {
                continue;
            }
            // 쉼표·마침표·줄바꿈 같은 기호는 재료나 문장의 경계라서 넘지 않고, 공백으로만 띄운 이웃 낱말만 잇습니다("코코넛 밀크, 티백"은 잇지 않음).
            for (String segment : text.toLowerCase(Locale.ROOT).split("[^가-힣a-z0-9 \\t]+")) {
                String[] parts = segment.trim().split("[ \\t]+");
                for (int i = 0; i + 1 < parts.length; i++) {
                    if (parts[i].isBlank() || parts[i + 1].isBlank()) {
                        continue;
                    }
                    String joined = parts[i] + parts[i + 1];
                    for (String compound : compounds) {
                        if (joined.contains(compound)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    // 탐지 용어 중 하나라도 어떤 토큰과 매칭되면 true입니다.
    private boolean matchesAny(Set<String> terms, List<String> tokens) {
        for (String term : terms) {
            if (term.isBlank()) {
                continue;
            }
            for (String token : tokens) {
                if (matches(term, token)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * 한 글자 용어는 토큰 전체가 같을 때만 인정한다.
     *
     * <p>"밀"이 "밀크"에, "게"가 "돌게이"에 걸리는 오탐을 막기 위해서다. 한 글자
     * 알레르겐의 실제 탐지는 사전의 파생 재료 목록(밀가루, 국수, 게살 등)이 담당한다.
     */
    private boolean matches(String term, String token) {
        return term.length() == 1 ? token.equals(term) : token.contains(term);
    }

    // 모든 텍스트를 소문자로 바꾸고 한글/영문/숫자가 아닌 문자 기준으로 잘라 중복 없는 토큰 목록을 만듭니다.
    private List<String> tokenize(List<String> texts) {
        Set<String> tokens = new LinkedHashSet<>();
        if (texts == null) {
            return List.of();
        }
        for (String text : texts) {
            if (text == null || text.isBlank()) {
                continue;
            }
            String normalized = text.toLowerCase(Locale.ROOT);
            for (String raw : normalized.split("[^가-힣a-z0-9]+")) {
                String token = raw.trim();
                if (!token.isBlank()) {
                    tokens.add(token);
                }
            }
        }
        return List.copyOf(tokens);
    }
}
