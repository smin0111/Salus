package com.salus.healthytable.controller;

import com.salus.healthytable.security.AuthenticatedUserProvider;
import com.salus.healthytable.service.MonthlySubscriptionService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/payments/monthly")
public class MonthlySubscriptionController {
    private final MonthlySubscriptionService subscriptions;
    private final AuthenticatedUserProvider auth;
    public record Activation(String billingKey, String issueId) {}

    @GetMapping public MonthlySubscriptionService.Status status() { return subscriptions.status(auth.requireUserId()); }
    @PostMapping("/setup") public MonthlySubscriptionService.Setup setup() { return subscriptions.setup(auth.requireUserId()); }
    @PostMapping("/activate") public MonthlySubscriptionService.Status activate(@RequestBody Activation body) {
        return subscriptions.activate(auth.requireUserId(), body.billingKey(), body.issueId());
    }
    @PostMapping("/cancel") public MonthlySubscriptionService.Status cancel() { return subscriptions.cancel(auth.requireUserId()); }
}
