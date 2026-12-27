package com.salus.healthytable.controller;

import com.salus.healthytable.domain.SocialProvider;
import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.AccountAccessService;
import com.salus.healthytable.service.SocialCredentialVerifier;
import com.salus.healthytable.service.VerifiedSocialIdentity;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;

import static org.mockito.Mockito.*;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class AccountAccessControllerTest {
    private static final String REMOVE = "/api/users/me/login-methods/GOOGLE/disconnect";
    private final AccountAccessService access = mock(AccountAccessService.class);
    private final SocialCredentialVerifier verifier = mock(SocialCredentialVerifier.class);
    private MockMvc mvc;

    @BeforeEach
    void setUp() {
        var auth = mock(AuthenticatedUserProvider.class);
        when(auth.requireUserId()).thenReturn(42L);
        mvc = MockMvcBuilders.standaloneSetup(new AccountAccessController(auth, access, verifier)).build();
    }

    @Test
    void logoutAndPasswordUseTheAuthenticatedMember() throws Exception {
        mvc.perform(post("/api/users/me/logout-all")).andExpect(status().isNoContent());
        verify(access).logoutAll(42L, 0L);
        when(access.changePassword(42L, 0L, "current", "replacement")).thenReturn(true);
        mvc.perform(post("/api/users/me/password").contentType(APPLICATION_JSON)
                .content("""
                        {"currentPassword":"current","newPassword":"replacement","userId":"17"}
                        """)).andExpect(status().isNoContent());
        mvc.perform(post("/api/users/me/password").contentType(APPLICATION_JSON).content("{}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void disconnectRequiresProofOfAnotherLogin() throws Exception {
        mvc.perform(post(REMOVE).contentType(APPLICATION_JSON).content("""
                {"provider":"GOOGLE"}
                """)).andExpect(status().isForbidden());
        verifyNoInteractions(verifier, access);
        when(access.disconnect(42L, 0L, SocialProvider.GOOGLE, "current", null)).thenReturn(true);
        mvc.perform(post(REMOVE).contentType(APPLICATION_JSON).content("""
                {"password":"current"}
                """)).andExpect(status().isNoContent());
    }

    @Test
    void socialProofMustBeVerifiedForTheSignedInAccount() throws Exception {
        var identity = new VerifiedSocialIdentity(SocialProvider.NAVER, "member", null, false, "test", Instant.now());
        when(verifier.verify(eq(SocialProvider.NAVER), argThat(r -> "once".equals(r.getCode())), eq(42L)))
                .thenReturn(identity);
        when(access.disconnect(42L, 0L, SocialProvider.GOOGLE, null, identity)).thenReturn(true);
        mvc.perform(post(REMOVE).contentType(APPLICATION_JSON).content("""
                {"provider":"NAVER","code":"once"}
                """)).andExpect(status().isNoContent());
        mvc.perform(post(REMOVE).contentType(APPLICATION_JSON).content("""
                {"provider":"NAVER","code":"invalid"}
                """)).andExpect(status().isForbidden());
    }
}
