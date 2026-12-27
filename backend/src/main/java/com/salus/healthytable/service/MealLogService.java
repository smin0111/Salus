package com.salus.healthytable.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.salus.healthytable.domain.MealLog;
import com.salus.healthytable.domain.User;
import com.salus.healthytable.domain.RetiredSnackRequest;
import com.salus.healthytable.repository.RetiredSnackRequestRepository;
import com.salus.healthytable.dto.MealLogDTO;
import com.salus.healthytable.dto.MealEditRequest;
import com.salus.healthytable.dto.MealSnackDto;
import com.salus.healthytable.repository.MealLogRepository;
import com.salus.healthytable.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.HashMap;
import java.util.Set;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.core.type.TypeReference;

/**
 * 날짜별 식단 기록 저장/조회와 월간 식단 총평을 처리하는 서비스입니다.
 */
@Service
@RequiredArgsConstructor
public class MealLogService {

    // 입력 검증 기준값: 메뉴 이름 길이, JSON 필드 길이, 끼니당 최대 열량, 월간 분석 가능 연도 범위
    private static final int MAX_MEAL_NAME_LENGTH = 255;
    private static final int MAX_JSON_FIELD_LENGTH = 20_000;
    private static final int MAX_MEAL_CALORIES = 5000;
    private static final int MIN_ANALYSIS_YEAR = 2000;
    private static final int MAX_ANALYSIS_YEAR = 2100;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Set<String> MEAL_SLOTS = Set.of("breakfast", "lunch", "dinner", "snacks");
    // 간식 항목 단위 저장: 하루 최대 개수, 요청 번호 형식
    private static final int MAX_SNACK_ITEMS = 50;
    private static final java.util.regex.Pattern SNACK_REQUEST_ID = java.util.regex.Pattern.compile("[A-Za-z0-9_-]{8,64}");
    private static final String SNACKS_CHANGED = "그사이 간식 목록이 바뀌었어요. 최신 목록을 확인한 뒤 다시 시도해 주세요.";

    private final MealLogRepository mealLogRepository;
    private final UserRepository userRepository;
    private final RetiredSnackRequestRepository retiredSnacks;

    // 사용자의 전체 식단 기록을 조회합니다.
    public List<MealLog> getMealLogs(User user) {
        return mealLogRepository.findByUser(user);
    }

    /**
     * 해당 날짜의 식단 기록이 있으면 수정하고, 없으면 새로 만듭니다(upsert).
     * 요청에 포함된 끼니만 바꾸고, 보내지 않은(null) 끼니는 기존 값을 그대로 둡니다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MealLog saveOrUpdateMealLog(User user, MealLogDTO dto) {
        validateMealLog(dto);
        lockMember(user);
        // 채팅 저장 트랜잭션이 먼저 조회했어도, 여기서는 직전에 커밋된 식단을 잠그고 읽습니다.
        Optional<MealLog> existingLog = mealLogRepository.findByUserAndRecordDate(user, dto.getRecordDate());

        if (dto.isCheckDay()) verifyDay(existingLog.orElse(null), dto.getExpectedDay());

        MealLog mealLog;
        if (existingLog.isPresent()) {
            mealLog = existingLog.get();
        } else {
            mealLog = new MealLog();
            mealLog.setUser(user);
            mealLog.setRecordDate(dto.getRecordDate());
        }

        if (dto.getBreakfast() != null) {
            writeMeal(mealLog, "breakfast", new Meal(dto.getBreakfast(), dto.getBreakfastCalories(), Boolean.TRUE.equals(dto.getIsAiBreakfast()), null));
        }
        if (dto.getLunch() != null) {
            writeMeal(mealLog, "lunch", new Meal(dto.getLunch(), dto.getLunchCalories(), Boolean.TRUE.equals(dto.getIsAiLunch()), null));
        }
        if (dto.getDinner() != null) {
            writeMeal(mealLog, "dinner", new Meal(dto.getDinner(), dto.getDinnerCalories(), Boolean.TRUE.equals(dto.getIsAiDinner()), null));
        }
        if (dto.getSnacks() != null) {
            // 간식은 항목 단위 API로 추가·수정합니다. 이미 간식이 있는 날을 통째로 덮어쓰면
            // 다른 창에서 항목 단위로 바꾼 내용이 사라지므로, 비어 있는 날에만 전체 저장을 허용합니다.
            if (!emptyJson(storedJson(mealLog.getSnacks()))) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "간식은 항목별로 추가·수정해 주세요. 목록을 새로 불러온 뒤 다시 시도해 주세요.");
            }
            mealLog.setSnacks(dto.getSnacks());
        }

        // 상세 정보/통계 JSON 필드 갱신
        if (dto.getMealDetails() != null) {
            // 기존 상세 정보를 통째로 덮어쓰지 않도록, 기존 JSON과 새 JSON을 키 단위로 합칩니다.
            // 예) 기존 {breakfast: ...}에 새 {lunch: ...}를 보내면 결과는 {breakfast: ..., lunch: ...}
            try {
                Map<String, Object> currentDetails = new HashMap<>();

                if (mealLog.getMealDetails() != null && !mealLog.getMealDetails().isEmpty()) {
                    try {
                        currentDetails = OBJECT_MAPPER.readValue(mealLog.getMealDetails(),
                                new TypeReference<Map<String, Object>>() {
                                });
                    } catch (Exception ignored) {
                        // 기존 값이 깨진 JSON이면 무시하고 빈 상태에서 다시 시작합니다.
                        currentDetails = new HashMap<>();
                    }
                }

                Map<String, Object> newDetails = OBJECT_MAPPER.readValue(dto.getMealDetails(),
                        new TypeReference<Map<String, Object>>() {
                        });
                currentDetails.putAll(newDetails);

                mealLog.setMealDetails(OBJECT_MAPPER.writeValueAsString(currentDetails));
            } catch (Exception e) {
                throw new IllegalArgumentException("식단 상세 JSON 형식이 올바르지 않습니다.");
            }
            // 요청마다 20000자 제한을 지켜도 다른 키로 계속 합치면 한 행이 끝없이 커지므로, 합친 결과에도 같은 제한을 둡니다(2026-11-06 보안 점검).
            if (mealLog.getMealDetails().length() > MAX_JSON_FIELD_LENGTH) {
                throw new IllegalArgumentException("하루 식단 상세 정보가 너무 커요. 일부 항목을 지운 뒤 다시 저장해 주세요.");
            }
        }

        if (dto.getDailyStats() != null) {
            // 하루 통계는 보통 그날 데이터를 기준으로 다시 계산해서 보내므로, 합치지 않고 최신 값으로 덮어씁니다.
            mealLog.setDailyStats(dto.getDailyStats());
        }

        return mealLogRepository.save(mealLog);
    }

    public record EditResult(MealLog source, MealLog destination) {}

    private record Meal(String name, Integer calories, Boolean ai, BigDecimal servings) {
        boolean occupied() {
            return name != null || calories != null || Boolean.TRUE.equals(ai) || servings != null;
        }
    }

    private Meal readMeal(MealLog day, String slot) {
        return switch (slot) {
            case "breakfast" -> new Meal(day.getBreakfast(), day.getBreakfastCalories(), day.getIsAiBreakfast(), day.getBreakfastServings());
            case "lunch" -> new Meal(day.getLunch(), day.getLunchCalories(), day.getIsAiLunch(), day.getLunchServings());
            case "dinner" -> new Meal(day.getDinner(), day.getDinnerCalories(), day.getIsAiDinner(), day.getDinnerServings());
            default -> throw new IllegalArgumentException("아침, 점심, 저녁 중에서 선택해 주세요.");
        };
    }

    private void writeMeal(MealLog day, String slot, Meal meal) {
        switch (slot) {
            case "breakfast" -> {
                day.setBreakfast(meal.name());
                day.setBreakfastCalories(meal.calories());
                day.setIsAiBreakfast(meal.ai());
                day.setBreakfastServings(meal.servings());
            }
            case "lunch" -> {
                day.setLunch(meal.name());
                day.setLunchCalories(meal.calories());
                day.setIsAiLunch(meal.ai());
                day.setLunchServings(meal.servings());
            }
            case "dinner" -> {
                day.setDinner(meal.name());
                day.setDinnerCalories(meal.calories());
                day.setIsAiDinner(meal.ai());
                day.setDinnerServings(meal.servings());
            }
            default -> throw new IllegalArgumentException("끼니를 확인해 주세요.");
        }
        day.setDailyStats(null);
    }

    private void verifyDay(MealLog day, MealEditRequest.Day expected) {
        if (day == null && expected == null) return;
        if (day == null || expected == null || !day.getId().equals(expected.id())
                || expected.version() == null || day.getVersion() != expected.version()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "식사 기록이 변경됐어요. 새로 불러온 뒤 확인해 주세요.");
        }
    }

    private ObjectNode editDetails(MealLog day) {
        JsonNode value = storedJson(day.getMealDetails());
        if (value == null || value.isNull()) return OBJECT_MAPPER.createObjectNode();
        if (value instanceof ObjectNode details) return details;
        throw new ResponseStatusException(HttpStatus.CONFLICT, "기존 식사 상세를 확인할 수 없어요.");
    }

    // 회원 잠금 안에서 출발일과 도착일을 검증한다. 이동을 삭제와 추가 요청으로 나누지 않는다.
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public EditResult editMeal(User user, MealEditRequest request) {
        if (request == null || request.fromDate() == null || request.toDate() == null
                || request.fromSlot() == null || request.toSlot() == null || request.name() == null
                || request.source() == null || request.toDate().getYear() < 1000 || request.toDate().getYear() > 9999) {
            throw new IllegalArgumentException("식사와 날짜를 확인해 주세요.");
        }
        String name = normalizeMealName(request.name(), "메뉴");
        BigDecimal servings = request.servings();
        if (servings != null && (servings.signum() <= 0 || servings.compareTo(new BigDecimal("999.99")) > 0
                || servings.stripTrailingZeros().scale() > 2)) {
            throw new IllegalArgumentException("인분은 0보다 크고 소수 둘째 자리까지 입력해 주세요.");
        }
        BigDecimal kcal = request.calories();
        if (kcal != null && (kcal.signum() < 0 || kcal.compareTo(BigDecimal.valueOf(MAX_MEAL_CALORIES)) > 0
                || kcal.stripTrailingZeros().scale() > 0)) {
            throw new IllegalArgumentException("열량은 0~5000 사이의 정수로 입력해 주세요.");
        }
        lockMember(user);
        MealLog from = mealLogRepository.findByUserAndRecordDate(user, request.fromDate()).orElse(null);
        verifyDay(from, request.source());
        String origin = request.fromSlot(), target = request.toSlot();
        Meal original = readMeal(from, origin);
        if (original.name() == null || original.name().isBlank()) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "원래 식사 기록을 확인할 수 없어요.");
        }
        boolean sameDay = request.fromDate().equals(request.toDate());
        boolean sameSlot = sameDay && origin.equals(target);
        MealLog to = sameDay ? from : mealLogRepository.findByUserAndRecordDate(user, request.toDate()).orElse(null);
        verifyDay(to, request.destination());
        if (to == null) {
            to = new MealLog();
            to.setUser(user);
            to.setRecordDate(request.toDate());
        }
        ObjectNode before = editDetails(from);
        ObjectNode after = sameDay ? before : editDetails(to);
        Meal existing = readMeal(to, target);
        if (!sameSlot && !request.replace() && (existing.occupied() || after.hasNonNull(target))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이동할 끼니에 기록이 있어요. 교체 여부를 확인해 주세요.");
        }
        boolean renamed = !name.equals(normalizeMealName(original.name(), "메뉴"));
        if (renamed && !request.detachRecipe() && (Boolean.TRUE.equals(original.ai()) || before.hasNonNull(origin))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "메뉴를 바꾸면 기존 레시피 연결이 해제돼요.");
        }
        JsonNode detail = before.remove(origin);
        if (renamed || detail == null || detail.isNull()) after.remove(target);
        else after.set(target, detail);
        String encoded = after.isEmpty() ? null : after.toString();
        if (encoded != null && encoded.length() > MAX_JSON_FIELD_LENGTH) {
            throw new IllegalArgumentException("이동할 날짜의 식단 상세 정보가 너무 커요.");
        }
        if (!sameSlot) writeMeal(from, origin, new Meal(null, null, false, null));
        writeMeal(to, target, new Meal(name, kcal == null ? null : kcal.intValueExact(),
                renamed ? Boolean.FALSE : original.ai(), servings));
        to.setMealDetails(encoded);
        if (!sameDay) {
            from.setMealDetails(before.isEmpty() ? null : before.toString());
            if (!readMeal(from, "breakfast").occupied() && !readMeal(from, "lunch").occupied()
                    && !readMeal(from, "dinner").occupied() && before.isEmpty() && emptyJson(storedJson(from.getSnacks()))) {
                mealLogRepository.delete(from);
                from = null;
            }
        }
        mealLogRepository.saveAndFlush(to);
        return new EditResult(sameDay ? null : from, to);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteMeal(User user, LocalDate date, String slot) {
        deleteMeal(user, date, slot, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteMeal(User user, LocalDate date, String slot, MealEditRequest.Day expected) {
        if (!MEAL_SLOTS.contains(slot)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "삭제할 끼니를 확인해 주세요.");
        }
        lockMember(user);
        Optional<MealLog> current = mealLogRepository.findByUserAndRecordDate(user, date);
        if (expected != null) verifyDay(current.orElse(null), expected);
        current.ifPresent(log -> {
            JsonNode details = storedJson(log.getMealDetails());
            boolean removedDetails = details instanceof ObjectNode fields && fields.remove(slot) != null;
            if (removedDetails) log.setMealDetails(details.isEmpty() ? null : details.toString());

            switch (slot) {
                case "breakfast", "lunch", "dinner" -> {
                    if (!removedDetails && !readMeal(log, slot).occupied()) return;
                    writeMeal(log, slot, new Meal(null, null, false, null));
                }
                case "snacks" -> {
                    JsonNode snacks = storedJson(log.getSnacks());
                    if (!removedDetails && emptyJson(snacks)) return;
                    if (snacks != null && snacks.isArray()) {
                        for (JsonNode item : snacks) retireSnack(user, date, item);
                    }
                    log.setSnacks(null);
                }
            }
            log.setDailyStats(null);
            if (log.getBreakfast() == null && log.getLunch() == null && log.getDinner() == null
                    && log.getBreakfastCalories() == null && log.getLunchCalories() == null && log.getDinnerCalories() == null
                    && !Boolean.TRUE.equals(log.getIsAiBreakfast()) && !Boolean.TRUE.equals(log.getIsAiLunch())
                    && !Boolean.TRUE.equals(log.getIsAiDinner()) && emptyJson(details) && emptyJson(storedJson(log.getSnacks()))) {
                mealLogRepository.delete(log);
            }
        });
    }

    /**
     * 간식 하나를 그날 목록 끝에 추가합니다. 같은 requestId로 이미 추가했으면 다시 추가하지 않고 현재 기록을 돌려줍니다.
     * 같은 날짜와 requestId에 다른 이름이 오거나 삭제 후 재전송되면 409입니다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MealLog addSnack(User user, LocalDate date, MealSnackDto.AddRequest request) {
        if (date == null) throw new IllegalArgumentException("식단 기록 날짜를 입력해 주세요.");
        String name = requireSnackName(request == null ? null : request.name());
        String requestId = request == null ? null : request.requestId();
        if (requestId == null || !SNACK_REQUEST_ID.matcher(requestId).matches()) {
            throw new IllegalArgumentException("간식 요청 번호가 올바르지 않습니다.");
        }
        lockMember(user);
        if (retiredSnacks.existsByUserIdAndRequestDigest(user.getId(), RetiredSnackRequest.digest(date, requestId))) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이미 삭제한 간식이에요. 최신 목록을 확인해 주세요.");
        }
        MealLog log = mealLogRepository.findByUserAndRecordDate(user, date).orElseGet(() -> {
            MealLog created = new MealLog();
            created.setUser(user);
            created.setRecordDate(date);
            return created;
        });
        ArrayNode items = snackItems(log);
        for (JsonNode item : items) {
            if (item.isObject() && requestId.equals(item.path("requestId").asText(null))) {
                if (name.equals(snackName(item))) return log;
                throw new ResponseStatusException(HttpStatus.CONFLICT, "같은 요청 번호로 다른 간식이 들어왔어요. 다시 시도해 주세요.");
            }
        }
        // 개수·길이 제한은 같은 요청의 재전송을 먼저 성공 처리한 뒤 확인합니다.
        if (items.size() >= MAX_SNACK_ITEMS) {
            throw new IllegalArgumentException("간식은 하루 " + MAX_SNACK_ITEMS + "개까지 기록할 수 있어요.");
        }
        ObjectNode added = items.addObject();
        added.put("id", java.util.UUID.randomUUID().toString());
        added.put("requestId", requestId);
        added.put("name", name);
        saveSnackItems(log, items);
        return mealLogRepository.save(log);
    }

    /**
     * 간식 하나의 이름을 바꿉니다. 다른 필드와 다른 간식·끼니는 그대로 둡니다.
     * id가 없던 예전 항목은 이때 id를 붙입니다. 그사이 목록이 바뀌었으면 409입니다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public MealLog updateSnack(User user, LocalDate date, int index, MealSnackDto.ChangeRequest request) {
        String name = requireSnackName(request == null ? null : request.name());
        lockMember(user);
        MealLog log = mealLogRepository.findByUserAndRecordDate(user, date)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.CONFLICT, SNACKS_CHANGED));
        ArrayNode items = snackItems(log);
        int target = locateSnack(items, index, request);
        if (target < 0) throw new ResponseStatusException(HttpStatus.CONFLICT, SNACKS_CHANGED);
        JsonNode current = items.get(target);
        ObjectNode updated = current.isObject() ? ((ObjectNode) current).deepCopy() : OBJECT_MAPPER.createObjectNode();
        if (!updated.hasNonNull("id")) updated.put("id", java.util.UUID.randomUUID().toString());
        updated.put("name", name);
        items.set(target, updated);
        saveSnackItems(log, items);
        return mealLogRepository.save(log);
    }

    /**
     * 간식 하나를 지웁니다. 지우려던 id가 이미 없으면(재시도 등) 성공으로 봅니다. 마지막 간식이면 간식 칸을 비우고,
     * 그날 기록이 모두 비면 기록을 지웁니다.
     */
    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void deleteSnack(User user, LocalDate date, int index, MealSnackDto.ChangeRequest request) {
        lockMember(user);
        Optional<MealLog> found = mealLogRepository.findByUserAndRecordDate(user, date);
        boolean byId = request != null && request.expectedId() != null && !request.expectedId().isBlank();
        if (found.isEmpty()) {
            if (byId) return;
            throw new ResponseStatusException(HttpStatus.CONFLICT, SNACKS_CHANGED);
        }
        MealLog log = found.get();
        ArrayNode items = snackItems(log);
        int target = locateSnack(items, index, request);
        if (target < 0) {
            if (byId) return;
            throw new ResponseStatusException(HttpStatus.CONFLICT, SNACKS_CHANGED);
        }
        if (items.size() == 1) {
            deleteMeal(user, date, "snacks");
            return;
        }
        retireSnack(user, date, items.remove(target));
        saveSnackItems(log, items);
    }

    // 회원 잠금을 보유한 삭제 트랜잭션에서만 호출한다. 예전 묶음에는 요청 번호가 없다.
    private void retireSnack(User user, LocalDate date, JsonNode item) {
        String key = item.path("requestId").asText("");
        if (SNACK_REQUEST_ID.matcher(key).matches()) {
            retiredSnacks.save(new RetiredSnackRequest(user.getId(), RetiredSnackRequest.digest(date, key)));
        }
    }

    private String requireSnackName(String value) {
        String name = normalizeMealName(value, "간식 이름");
        if (name == null) throw new IllegalArgumentException("간식 이름을 입력해 주세요.");
        return name;
    }

    // 저장된 간식을 배열로 읽습니다. 읽을 수 없으면 덮어쓰지 않도록 409입니다.
    private ArrayNode snackItems(MealLog log) {
        JsonNode stored = storedJson(log.getSnacks());
        if (stored == null || stored.isNull()) return OBJECT_MAPPER.createArrayNode();
        if (!stored.isArray()) throw new ResponseStatusException(HttpStatus.CONFLICT, "저장된 간식 정보를 읽을 수 없어요.");
        // 같은 id가 둘 이상이면 id로 한 항목을 정확히 가리킬 수 없으므로(삭제 재시도가 다른 항목을 지울 수 있음) 바꾸지 않습니다.
        java.util.Set<String> ids = new java.util.HashSet<>();
        for (JsonNode item : stored) {
            String id = snackId(item);
            if (id != null && !ids.add(id)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "저장된 간식 정보를 읽을 수 없어요.");
            }
        }
        return (ArrayNode) stored;
    }

    private void saveSnackItems(MealLog log, ArrayNode items) {
        String json = items.toString();
        if (json.length() > MAX_JSON_FIELD_LENGTH) {
            throw new IllegalArgumentException("하루 간식 정보가 너무 커요. 일부 항목을 지운 뒤 다시 저장해 주세요.");
        }
        log.setSnacks(json);
        log.setDailyStats(null);
    }

    // 문자열 항목은 그 자체, 객체 항목은 name 글자입니다. 그 밖은 이름 없음(null)입니다.
    private static String snackName(JsonNode item) {
        if (item == null) return null;
        if (item.isTextual()) return item.asText();
        JsonNode name = item.get("name");
        return name != null && name.isTextual() ? name.asText() : null;
    }

    private static String snackId(JsonNode item) {
        JsonNode id = item != null && item.isObject() ? item.get("id") : null;
        return id != null && id.isTextual() ? id.asText() : null;
    }

    /**
     * 요청이 가리키는 간식의 위치를 찾습니다. id로 찾았는데 목록에 없으면 -1입니다.
     * id 항목은 위치·이름이, 예전 항목은 전체 이름 목록이 클라이언트가 본 것과 달라졌으면 409입니다.
     */
    private int locateSnack(ArrayNode items, int index, MealSnackDto.ChangeRequest request) {
        if (request == null) throw new ResponseStatusException(HttpStatus.CONFLICT, SNACKS_CHANGED);
        String expectedId = request.expectedId() == null || request.expectedId().isBlank() ? null : request.expectedId();
        if (expectedId != null) {
            for (int i = 0; i < items.size(); i++) {
                if (expectedId.equals(snackId(items.get(i)))) {
                    if (i != index || !java.util.Objects.equals(snackName(items.get(i)), request.expectedName())) {
                        throw new ResponseStatusException(HttpStatus.CONFLICT, SNACKS_CHANGED);
                    }
                    return i;
                }
            }
            return -1;
        }
        // id 없는 예전 항목: 클라이언트가 받은 목록 전체(각 항목의 id 유무·이름·다른 필드까지)가 지금과 같아야 합니다.
        JsonNode expected;
        try {
            expected = request.expectedSnacks() == null ? null : OBJECT_MAPPER.readTree(request.expectedSnacks());
        } catch (Exception e) {
            expected = null;
        }
        if (expected == null || !expected.equals(items)
                || index < 0 || index >= items.size() || snackId(items.get(index)) != null
                || !java.util.Objects.equals(snackName(items.get(index)), request.expectedName())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, SNACKS_CHANGED);
        }
        return index;
    }

    private void lockMember(User user) {
        // 기록이 없는 날짜에도 같은 회원의 저장, 삭제 및 탈퇴를 직렬화합니다.
        userRepository.findByIdForUpdate(user.getId())
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "사용자를 찾을 수 없습니다."));
    }

    private JsonNode storedJson(String value) {
        try {
            return value == null ? null : OBJECT_MAPPER.readTree(value);
        } catch (JsonProcessingException error) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "저장된 식단 상세 정보를 읽을 수 없어요.");
        }
    }

    private boolean emptyJson(JsonNode value) {
        return value == null || value.isNull() || (value.isContainerNode() && value.isEmpty());
    }

    // 월간 식단 총평 생성에 사용하는 AI 서비스 (final 필드라 @RequiredArgsConstructor 생성자로 주입됩니다)
    private final com.salus.healthytable.service.GeminiService geminiService;
    // 같은 기록이면 저장한 총평을 다시 쓰고, 새로 만드는 횟수·동시 실행을 제한합니다.
    private final MonthlyAnalysisGuard monthlyAnalysisGuard;

    /**
     * 지정한 연/월의 식단 기록을 모아 AI 총평을 받습니다.
     */
    public String getMonthlyAnalysis(User user, int year, int month) {
        validateMonthlyAnalysisRange(year, month);
        // 해당 월의 첫날과 마지막 날을 구합니다.
        java.time.YearMonth yearMonth = java.time.YearMonth.of(year, month);
        java.time.LocalDate startDate = yearMonth.atDay(1);
        java.time.LocalDate endDate = yearMonth.atEndOfMonth();

        // 해당 월(1일~말일) 사이의 기록만 DB에서 조회합니다.
        List<MealLog> monthlyLogs = mealLogRepository.findByUserAndRecordDateBetween(user, startDate, endDate);

        // 기록이 없으면 LLM을 부르지 않는 고정 안내라 제한 없이 바로 돌려줍니다.
        if (monthlyLogs.isEmpty()) {
            return geminiService.analyzeMonthlyMealPlan(monthlyLogs).block();
        }
        // 이 메서드는 문자열을 바로 반환해야 하므로, 비동기(Mono) 결과가 올 때까지 기다렸다가(block) 꺼냅니다.
        return monthlyAnalysisGuard.getOrGenerate(user.getId(), yearMonth.toString(), fingerprint(monthlyLogs),
                () -> geminiService.analyzeMonthlyMealPlan(monthlyLogs).block());
    }

    // 총평에 들어가는 값(날짜·끼니)이 같으면 같은 지문입니다. 기록을 고치면 지문이 바뀌어 새로 만듭니다.
    private static String fingerprint(List<MealLog> logs) {
        StringBuilder source = new StringBuilder();
        logs.stream()
                .sorted(java.util.Comparator.comparing(MealLog::getRecordDate))
                .forEach(log -> source.append(log.getRecordDate()).append('\u0001')
                        .append(log.getBreakfast()).append('\u0001')
                        .append(log.getLunch()).append('\u0001')
                        .append(log.getDinner()).append('\u0002'));
        try {
            byte[] digest = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(source.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(digest);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    // 날짜는 필수이며, 메뉴 이름/열량/JSON 필드는 입력된 경우에만 형식과 범위를 검사하고 정규화합니다.
    private void validateMealLog(MealLogDTO dto) {
        if (dto == null || dto.getRecordDate() == null) {
            throw new IllegalArgumentException("식단 기록 날짜를 입력해 주세요.");
        }

        dto.setBreakfast(normalizeMealName(dto.getBreakfast(), "아침 식단 이름"));
        dto.setLunch(normalizeMealName(dto.getLunch(), "점심 식단 이름"));
        dto.setDinner(normalizeMealName(dto.getDinner(), "저녁 식단 이름"));

        validateCalories(dto.getBreakfastCalories(), "아침 칼로리");
        validateCalories(dto.getLunchCalories(), "점심 칼로리");
        validateCalories(dto.getDinnerCalories(), "저녁 칼로리");

        dto.setSnacks(normalizeJson(dto.getSnacks(), "간식 정보 JSON 형식이 올바르지 않습니다."));
        validateWholeSnacks(dto.getSnacks());
        dto.setMealDetails(normalizeJsonObject(dto.getMealDetails(), "식단 상세 JSON 형식이 올바르지 않습니다."));
        dto.setDailyStats(normalizeJson(dto.getDailyStats(), "일일 통계 JSON 형식이 올바르지 않습니다."));
    }

    // null은 "해당 끼니를 수정하지 않음"이라는 뜻이므로 그대로 두고, 빈 문자열은 오류로 처리합니다.
    private String normalizeMealName(String value, String label) {
        if (value == null) {
            return null;
        }
        String normalized = value.replaceAll("\\s+", " ").trim();
        if (normalized.isBlank()) {
            throw new IllegalArgumentException(label + "을 입력해 주세요.");
        }
        if (normalized.length() > MAX_MEAL_NAME_LENGTH) {
            throw new IllegalArgumentException(label + "은 255자 이하로 입력해 주세요.");
        }
        return normalized;
    }

    private void validateCalories(Integer calories, String label) {
        if (calories == null) {
            return;
        }
        if (calories < 0 || calories > MAX_MEAL_CALORIES) {
            throw new IllegalArgumentException(label + "는 0부터 5000kcal 사이로 입력해 주세요.");
        }
    }

    // 문자열이 올바른 JSON인지 파싱해 보고, 길이 제한도 확인합니다.
    // 전체 저장으로 처음 간식 목록을 받을 때도 항목 단위 API와 같은 형식(배열, 최대 개수)만 받습니다.
    // 객체 등을 저장하면 이후 항목 단위 변경이 모두 409가 되어 그날 간식을 고칠 수 없게 됩니다.
    private void validateWholeSnacks(String snacks) {
        if (snacks == null) {
            return;
        }
        JsonNode parsed;
        try {
            parsed = OBJECT_MAPPER.readTree(snacks);
        } catch (Exception e) {
            throw new IllegalArgumentException("간식 정보 JSON 형식이 올바르지 않습니다.");
        }
        if (parsed == null || parsed.isNull()) {
            return;
        }
        if (!parsed.isArray()) {
            throw new IllegalArgumentException("간식 정보는 목록 형식이어야 합니다.");
        }
        if (parsed.size() > MAX_SNACK_ITEMS) {
            throw new IllegalArgumentException("간식은 하루 " + MAX_SNACK_ITEMS + "개까지 기록할 수 있어요.");
        }
        // id·requestId는 서버가 항목 단위 API에서만 붙입니다. 클라이언트가 보낸 값은 중복될 수 있어 받지 않습니다.
        // 이름 없는 항목은 화면에 보이지 않아 고치거나 지울 수 없으므로, 항목 단위 API와 같은 이름 규칙(1~255자)을 적용합니다.
        for (JsonNode item : parsed) {
            if (item.isObject() && (item.has("id") || item.has("requestId"))) {
                throw new IllegalArgumentException("간식 항목 번호는 서버가 정해요. 간식은 항목별로 추가해 주세요.");
            }
            JsonNode name = item.isObject() ? item.get("name") : item;
            if (name == null || !name.isTextual()) {
                throw new IllegalArgumentException("간식 이름을 입력해 주세요.");
            }
            requireSnackName(name.asText());
        }
    }

    private String normalizeJson(String value, String message) {
        if (value == null) {
            return null;
        }
        String normalized = value.trim();
        if (normalized.isBlank()) {
            throw new IllegalArgumentException(message);
        }
        if (normalized.length() > MAX_JSON_FIELD_LENGTH) {
            throw new IllegalArgumentException("JSON 데이터는 20000자 이하로 입력해 주세요.");
        }
        try {
            OBJECT_MAPPER.readTree(normalized);
            return normalized;
        } catch (Exception e) {
            throw new IllegalArgumentException(message);
        }
    }

    // JSON이면서 객체({ ... }) 형태인지까지 확인합니다. 배열이나 숫자는 허용하지 않습니다.
    private String normalizeJsonObject(String value, String message) {
        String normalized = normalizeJson(value, message);
        if (normalized == null) {
            return null;
        }
        try {
            OBJECT_MAPPER.readValue(normalized, new TypeReference<Map<String, Object>>() {
            });
            return normalized;
        } catch (Exception e) {
            throw new IllegalArgumentException(message);
        }
    }

    private void validateMonthlyAnalysisRange(int year, int month) {
        if (year < MIN_ANALYSIS_YEAR || year > MAX_ANALYSIS_YEAR) {
            throw new IllegalArgumentException("연도는 2000년부터 2100년까지 입력해 주세요.");
        }
        if (month < 1 || month > 12) {
            throw new IllegalArgumentException("월은 1부터 12 사이로 입력해 주세요.");
        }
    }
}
