package com.tpverp.backend.document;

import java.util.List;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/opening-debts")
public class OpeningDebtController {
    private final OpeningDebtService service;
    public OpeningDebtController(OpeningDebtService service) { this.service = service; }

    @GetMapping("/{partyType}/payment-methods")
    public List<PaymentMethodController.PaymentMethodView> paymentMethods(@PathVariable String partyType,
            Authentication authentication) {
        return service.paymentMethods(supplier(partyType), authentication);
    }

    @GetMapping("/{partyType}")
    public List<OpeningDebtRepository.Debt> list(@PathVariable String partyType,
            @RequestParam(defaultValue = "0") int offset, @RequestParam(defaultValue = "50") int limit,
            @RequestParam(required = false) UUID partyId,
            Authentication authentication) {
        return service.list(supplier(partyType), partyId, offset, limit, authentication);
    }
    @PostMapping("/{partyType}/{documentId}/payments")
    public OpeningDebtService.PaymentResult pay(@PathVariable String partyType, @PathVariable UUID documentId,
            @RequestParam(required = false) UUID partyId,
            @RequestBody OpeningDebtService.PaymentRequest request, Authentication authentication) {
        return service.pay(supplier(partyType), documentId, partyId, request, authentication);
    }
    private static boolean supplier(String type) {
        return switch (type) {
            case "customers" -> false;
            case "suppliers" -> true;
            default -> throw new IllegalArgumentException("DEBT_PARTY_TYPE_INVALID");
        };
    }
}
