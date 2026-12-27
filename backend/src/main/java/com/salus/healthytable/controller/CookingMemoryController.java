package com.salus.healthytable.controller;

import com.salus.healthytable.dto.CookingMemoryDto;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.CookingMemoryService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** 내 조리 기억 조회·삭제 API입니다. */
@RestController
@RequestMapping("/api/users/me/cooking-memories")
@RequiredArgsConstructor
public class CookingMemoryController {

    private final AuthenticatedUserProvider authenticatedUserProvider;
    private final CookingMemoryService cookingMemoryService;

    @GetMapping
    public CookingMemoryDto.Page list(@RequestParam(required = false) Long before) {
        return cookingMemoryService.list(authenticatedUserProvider.requireUserId(), before);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable Long id) {
        cookingMemoryService.delete(authenticatedUserProvider.requireUserId(), id);
        return ResponseEntity.noContent().build();
    }
}
