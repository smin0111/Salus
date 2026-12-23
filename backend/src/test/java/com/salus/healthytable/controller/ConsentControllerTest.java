package com.salus.healthytable.controller;

import com.salus.healthytable.domain.ConsentType;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.ConsentService;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.Map;

import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class ConsentControllerTest {
    @Test
    void onlyReturnsSignedInMembersHistoryWithoutIdentifiersOrCaching() throws Exception {
        var auth = mock(AuthenticatedUserProvider.class);
        var service = mock(ConsentService.class);
        when(auth.requireUserId()).thenReturn(11L);
        var row = new ConsentService.Agreement(ConsentType.TERMS, "old", "2025-02-03");
        when(service.history(11L)).thenReturn(new ConsentService.History(Map.of(ConsentType.TERMS, "new"), List.of(row)));
        MockMvcBuilders.standaloneSetup(new ConsentController(service, auth)).build()
                .perform(get("/api/users/me/consents/history").param("userId", "12"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", "no-store"))
                .andExpect(jsonPath("$.versions.TERMS").value("new"))
                .andExpect(jsonPath("$.agreements[0].version").value("old"))
                .andExpect(jsonPath("$.agreements[0].type").value("TERMS"))
                .andExpect(jsonPath("$.agreements[0].agreedOn").value("2025-02-03"))
                .andExpect(jsonPath("$.agreements[0].userId").doesNotExist());
        verify(service).history(11L);
        verifyNoMoreInteractions(service);
    }
}
