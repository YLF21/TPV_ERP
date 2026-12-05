package com.tpverp.backend.party;

import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/customers")
public class CustomerController {

    private final CustomerService service;

    public CustomerController(CustomerService service) {
        this.service = service;
    }

    @GetMapping
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_READ','GESTION_CLIENTE_PROVEEDOR')")
    public List<CustomerService.CustomerView> list() {
        return service.list();
    }

    @GetMapping("/sale-options")
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_READ','GESTION_CLIENTE_PROVEEDOR','VENTA','GESTION_ALMACEN')")
    public List<SaleCustomerOption> saleOptions() {
        return service.list().stream()
                .map(SaleCustomerOption::from)
                .toList();
    }

    @GetMapping("/sale-options/search")
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_READ','GESTION_CLIENTE_PROVEEDOR','VENTA','GESTION_ALMACEN')")
    public List<CustomerService.SaleCustomerSearchView> searchSaleOptions(
            @RequestParam @Size(max = 120) String q,
            @RequestParam(defaultValue = "25") @Min(1) @Max(50) int limit) {
        return service.searchSaleOptions(q, limit);
    }

    @GetMapping("/sale-options/{id}")
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_READ','GESTION_CLIENTE_PROVEEDOR','VENTA','GESTION_ALMACEN')")
    public SaleCustomerOption saleOption(@PathVariable UUID id) {
        return SaleCustomerOption.from(service.get(id));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_READ','CUSTOMERS_WRITE','GESTION_CLIENTE_PROVEEDOR')")
    public CustomerService.CustomerView get(@PathVariable UUID id) {
        return service.get(id);
    }

    @PostMapping
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_WRITE','GESTION_CLIENTE_PROVEEDOR','VENTA')")
    public CustomerService.CustomerView create(@Valid @RequestBody CustomerRequest request) {
        return service.create(request.command());
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_WRITE','GESTION_CLIENTE_PROVEEDOR')")
    public CustomerService.CustomerView update(
            @PathVariable UUID id,
            @Valid @RequestBody CustomerRequest request) {
        return service.update(id, request.command());
    }

    @PatchMapping("/{id}/deactivate")
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_WRITE','GESTION_CLIENTE_PROVEEDOR')")
    public ResponseEntity<Void> deactivate(@PathVariable UUID id) {
        service.deactivate(id);
        return ResponseEntity.noContent().build();
    }

    @PatchMapping("/{id}/activate")
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_WRITE','GESTION_CLIENTE_PROVEEDOR')")
    public ResponseEntity<Void> activate(@PathVariable UUID id) {
        service.activate(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/{id}/member/activate")
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_WRITE','GESTION_CLIENTE_PROVEEDOR','VENTA')")
    public CustomerService.CustomerView activateMember(@PathVariable UUID id) {
        return service.activateMember(id);
    }

    @PostMapping("/{id}/member/deactivate")
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_WRITE','GESTION_CLIENTE_PROVEEDOR')")
    public CustomerService.CustomerView deactivateMember(@PathVariable UUID id) {
        return service.deactivateMember(id);
    }

    @PostMapping("/{id}/validate-fiscal")
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_READ','GESTION_CLIENTE_PROVEEDOR')")
    public CustomerService.CustomerView validateFiscalData(@PathVariable UUID id) {
        return service.validateFiscalData(id);
    }

    @PostMapping("/{id}/register-identity")
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_WRITE','GESTION_CLIENTE_PROVEEDOR')")
    public CustomerService.CustomerView registerIdentity(@PathVariable UUID id) {
        return service.registerIdentity(id);
    }

    @GetMapping("/{id}/balance-movements")
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_READ','GESTION_CLIENTE_PROVEEDOR')")
    public List<CustomerService.BalanceView> balanceMovements(@PathVariable UUID id) {
        return service.balanceMovements(id);
    }

    @PostMapping("/{id}/balance-movements")
    @PreAuthorize("hasRole('ADMIN') or hasAnyAuthority('CUSTOMERS_WRITE','GESTION_CLIENTE_PROVEEDOR')")
    public CustomerService.BalanceView moveBalance(
            @PathVariable UUID id,
            @Valid @RequestBody BalanceRequest request) {
        return service.moveBalance(id, request.amount(), request.reason());
    }

    public record CustomerRequest(
            @NotBlank @Size(max = 255) String fiscalName,
            DocumentType documentType,
            @jakarta.validation.constraints.Size(max = 64) String documentNumber,
            FiscalAddress address,
            @Size(max = 64) String phone,
            @Size(max = 320) String email,
            String notes,
            @NotNull @DecimalMin("0.00") @DecimalMax("100.00") BigDecimal discount,
            boolean isMember,
            String numMember,
            LocalDate birthday,
            CustomerGender gender,
            boolean commercialConsent,
            UUID preferredCommercialChannelId,
            Boolean creditEnabled,
            @DecimalMin("0.00") BigDecimal creditLimit,
            @DecimalMin("0") @DecimalMax("3650") Integer paymentTermDays,
            Boolean creditBlocked,
            Boolean blockOnOverdue,
            Boolean unlimitedCredit,
            List<CustomerAddressEntry> addresses,
            Long expectedVersion) {

        public CustomerRequest(String fiscalName, DocumentType documentType, String documentNumber,
                FiscalAddress address, String phone, String email, String notes, BigDecimal discount,
                boolean isMember, String numMember, LocalDate birthday, CustomerGender gender,
                boolean commercialConsent, UUID preferredCommercialChannelId, Boolean creditEnabled,
                BigDecimal creditLimit, Integer paymentTermDays, Boolean creditBlocked,
                Boolean blockOnOverdue, Boolean unlimitedCredit) {
            this(fiscalName, documentType, documentNumber, address, phone, email, notes, discount,
                    isMember, numMember, birthday, gender, commercialConsent, preferredCommercialChannelId,
                    creditEnabled, creditLimit, paymentTermDays, creditBlocked, blockOnOverdue,
                    unlimitedCredit, null, null);
        }

        public CustomerRequest(
                String fiscalName,
                DocumentType documentType,
                String documentNumber,
                FiscalAddress address,
                String phone,
                String email,
                String notes,
                BigDecimal discount,
                boolean isMember,
                String numMember,
                LocalDate birthday,
                CustomerGender gender,
                boolean commercialConsent,
                UUID preferredCommercialChannelId) {
            this(fiscalName, documentType, documentNumber, address, phone, email, notes,
                    discount, isMember, numMember, birthday, gender, commercialConsent,
                    preferredCommercialChannelId, null, null, null, null, null, null);
        }

        CustomerService.CustomerCommand command() {
            return new CustomerService.CustomerCommand(
                    fiscalName, documentType, documentNumber, address,
                    phone, email, notes, discount, isMember, numMember,
                    birthday, gender, commercialConsent, preferredCommercialChannelId,
                    creditEnabled, Boolean.TRUE.equals(unlimitedCredit) ? null : creditLimit,
                    creditLimit != null || Boolean.TRUE.equals(unlimitedCredit), paymentTermDays,
                    creditBlocked, blockOnOverdue, addresses, expectedVersion);
        }
    }

    public record BalanceRequest(
            @NotNull BigDecimal amount,
            @NotBlank String reason) {
    }

    public record SaleCustomerOption(
            UUID id,
            String clientId,
            String fiscalName,
            String documentNumber,
            boolean active,
            boolean activeMember,
            String memberCategoryName,
            BigDecimal memberDiscountPercent,
            BigDecimal memberBalance,
            boolean creditEnabled,
            BigDecimal creditLimit,
            int paymentTermDays,
            boolean creditBlocked,
            boolean blockOnOverdue,
            BigDecimal outstandingDebt,
            BigDecimal overdueDebt,
            BigDecimal availableCredit, List<CustomerAddressEntry> addresses) {

        static SaleCustomerOption from(CustomerService.CustomerView customer) {
            return new SaleCustomerOption(
                    customer.id(), customer.clientId(), customer.fiscalName(), customer.documentNumber(),
                    customer.active(),
                    customer.isMember(), customer.memberCategoryName(), customer.memberDiscountPercent(),
                    customer.balance(),
                    customer.creditEnabled(), customer.creditLimit(), customer.paymentTermDays(),
                    customer.creditBlocked(), customer.blockOnOverdue(), customer.outstandingDebt(),
                    customer.overdueDebt(), customer.availableCredit(), customer.addresses());
        }
    }
}
