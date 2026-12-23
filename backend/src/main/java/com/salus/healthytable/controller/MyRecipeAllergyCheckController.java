package com.salus.healthytable.controller;

import com.salus.healthytable.dto.MyRecipeDto;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.MyRecipeAllergyCheckService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 저장한 레시피의 알레르기 재확인(/api/my-recipes/{id}/allergy-check)입니다.
 * 로그인 필요(SecurityConfig 기본 규칙), 사용자는 인증 정보에서만 꺼내며 남의 레시피는 404입니다.
 */
@RestController
@RequestMapping("/api/my-recipes")
@RequiredArgsConstructor
public class MyRecipeAllergyCheckController {

    private final MyRecipeAllergyCheckService allergyCheckService;
    private final AuthenticatedUserProvider authenticatedUserProvider;

    @GetMapping("/{id}/allergy-check")
    public MyRecipeDto.AllergyCheck check(@PathVariable Long id) {
        return allergyCheckService.check(authenticatedUserProvider.requireUserId(), id);
    }
}
