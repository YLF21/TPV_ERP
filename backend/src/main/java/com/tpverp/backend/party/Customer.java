package com.tpverp.backend.party;

import com.tpverp.backend.organization.Company;
import jakarta.persistence.Column;
import jakarta.persistence.Embedded;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Objects;
import java.util.UUID;
import java.util.List;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

@Entity
@Table(name = "cliente")
public class Customer {

    @Id
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "empresa_id", nullable = false)
    private Company company;

    @Column(name = "client_id", nullable = false, length = 12, updatable = false)
    private String clientId;

    @Column(name = "client_code_store_id", nullable = false, updatable = false)
    private UUID clientCodeStoreId;

    @Column(name = "nombre_fiscal", nullable = false)
    private String fiscalName;

    @Enumerated(EnumType.STRING)
    @Column(name = "tipo_documento", length = 16)
    private DocumentType documentType;

    @Column(name = "numero_documento", length = 64)
    private String documentNumber;

    @Column(name = "saas_customer_id")
    private UUID saasCustomerId;

    @Column(name = "saas_identity_revision")
    private Long saasIdentityRevision;

    @Column(name = "saas_client_code", length = 40)
    private String saasClientCode;

    @Embedded
    private FiscalAddress fiscalAddress;

    @Column(length = 64)
    private String telefono;

    @Column(length = 320)
    private String email;

    @Column(columnDefinition = "text")
    private String observaciones;

    private LocalDate birthday;

    @Enumerated(EnumType.STRING)
    @Column(length = 16)
    private CustomerGender gender;

    @Column(name = "commercial_consent", nullable = false)
    private boolean commercialConsent;

    @Column(name = "preferred_commercial_channel_id")
    private UUID preferredCommercialChannelId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 16)
    private CustomerRate tarifa;

    @Column(nullable = false, precision = 5, scale = 2)
    private BigDecimal descuento;

    @Column(nullable = false)
    private boolean activo = true;

    @Column(name = "credit_enabled", nullable = false)
    private boolean creditEnabled = true;

    @Column(name = "credit_limit", precision = 19, scale = 2)
    private BigDecimal creditLimit;

    @Column(name = "payment_term_days", nullable = false)
    private int paymentTermDays = 30;

    @Column(name = "credit_blocked", nullable = false)
    private boolean creditBlocked;

    @Column(name = "block_on_overdue", nullable = false)
    private boolean blockOnOverdue;

    @Version
    private long version;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "addresses_json", nullable = false, columnDefinition = "jsonb")
    private List<CustomerAddressEntry> addresses = List.of();

    @Column(name = "saas_address_revision")
    private Long addressBookRevision;

    @Column(name = "address_sync_status", nullable = false, length = 16)
    private String addressSyncStatus = "LOCAL";

    @Column(name = "address_operation_id")
    private UUID addressOperationId;

    public List<CustomerAddressEntry> getAddresses() {
        return addresses == null || addresses.isEmpty() ? List.of(CustomerAddressEntry.from(this)) : List.copyOf(addresses);
    }
    public Long getAddressBookRevision() { return addressBookRevision; }
    public String getAddressSyncStatus() { return addressSyncStatus; }
    public UUID getAddressOperationId() { return addressOperationId; }

    void replaceAddresses(List<CustomerAddressEntry> entries) {
        addresses = CustomerAddressEntry.validated(entries);
        var primary = addresses.getFirst();
        fiscalAddress = primary.address() == null ? null : primary.address().local();
        telefono = primary.phone(); email = primary.email(); observaciones = primary.notes();
    }
    void addressPending(UUID operationId) { addressOperationId = operationId; addressSyncStatus = "PENDING"; }
    void addressConflict() { addressSyncStatus = "CONFLICT"; }
    void addressConfirmed(List<CustomerAddressEntry> entries, long revision) {
        replaceAddresses(entries); addressBookRevision = revision;
        addressOperationId = null; addressSyncStatus = "SYNCED";
    }

    protected Customer() {
    }

    public Customer(
            Company company,
            String fiscalName,
            DocumentType documentType,
            String documentNumber,
            FiscalAddress fiscalAddress,
            String phone,
            String email,
            String notes,
            CustomerRate rate,
            BigDecimal discount) {
        this(UUID.randomUUID(), company, fiscalName, documentType, documentNumber,
                fiscalAddress, phone, email, notes, rate, discount);
    }

    Customer(UUID id, Company company, String fiscalName, DocumentType documentType,
            String documentNumber, FiscalAddress fiscalAddress, String phone, String email,
            String notes, CustomerRate rate, BigDecimal discount) {
        this.id = Objects.requireNonNull(id, "id");
        this.company = Objects.requireNonNull(company, "empresa");
        update(fiscalName, documentType, documentNumber, fiscalAddress,
                phone, email, notes, rate, discount);
    }

    public void update(
            String fiscalName,
            DocumentType documentType,
            String documentNumber,
            FiscalAddress fiscalAddress,
            String phone,
            String email,
            String notes,
            CustomerRate rate,
            BigDecimal discount) {
        CustomerRate newRate = Objects.requireNonNull(rate, "tarifa");
        this.fiscalName = PartyValues.required(fiscalName, "nombreFiscal");
        this.documentNumber = PartyValues.document(documentNumber);
        this.documentType = this.documentNumber == null || documentType == null ? null
                : CustomerDocumentIdentity.canonicalType(documentType);
        this.fiscalAddress = fiscalAddress;
        this.telefono = PartyValues.optional(phone);
        this.email = PartyValues.optional(email);
        this.observaciones = PartyValues.optional(notes);
        this.tarifa = newRate;
        this.descuento = PartyValues.discount(discount);
    }

    public void updateProfile(
            LocalDate birthday,
            CustomerGender gender,
            boolean commercialConsent,
            UUID preferredCommercialChannelId) {
        if (commercialConsent && preferredCommercialChannelId == null) {
            throw new IllegalArgumentException("Debe elegir canal comercial");
        }
        this.birthday = birthday;
        this.gender = gender;
        this.commercialConsent = commercialConsent;
        this.preferredCommercialChannelId = preferredCommercialChannelId;
    }

    public UUID getSaasCustomerId() { return saasCustomerId; }
    public Long getSaasIdentityRevision() { return saasIdentityRevision; }
    public String getSaasClientCode() { return saasClientCode; }
    public UUID getClientCodeStoreId() { return clientCodeStoreId; }

    void linkSaasIdentity(UUID centralId, long revision) {
        if (centralId == null || revision < 0
                || (saasCustomerId != null && !saasCustomerId.equals(centralId))) {
            throw CustomerIdentityException.conflict();
        }
        saasCustomerId = centralId;
        saasIdentityRevision = revision;
    }

    void linkAdoptedSaasIdentity(UUID centralId, long revision, String centralCode) {
        if (centralCode == null || centralCode.isBlank() || centralCode.length() > 40
                || (saasClientCode != null && !saasClientCode.equals(centralCode))) {
            throw CustomerIdentityException.conflict();
        }
        linkSaasIdentity(centralId, revision);
        saasClientCode = centralCode;
    }

    public void configureCredit(
            boolean enabled,
            BigDecimal limit,
            int termDays,
            boolean blocked,
            boolean blockWhenOverdue) {
        if (limit != null && limit.signum() < 0) {
            throw new IllegalArgumentException("creditLimit no puede ser negativo");
        }
        if (termDays < 0 || termDays > 3650) {
            throw new IllegalArgumentException("paymentTermDays debe estar entre 0 y 3650");
        }
        creditEnabled = enabled;
        creditLimit = limit == null ? null : limit.setScale(2, java.math.RoundingMode.HALF_UP);
        paymentTermDays = termDays;
        creditBlocked = blocked;
        blockOnOverdue = blockWhenOverdue;
    }

    public void assignClientCode(UUID storeId, String code) {
        if (clientId != null) {
            throw new IllegalStateException("El codigo de cliente es inmutable");
        }
        clientCodeStoreId = Objects.requireNonNull(storeId, "tienda");
        clientId = PartyValues.required(code, "clientId");
    }

    public boolean hasCompleteFiscalData() {
        return fiscalName != null && documentType != null && documentNumber != null
                && fiscalAddress != null && fiscalAddress.isComplete();
    }

    public void deactivate() {
        activo = false;
    }

    public void activate() {
        activo = true;
    }

    public UUID getId() {
        return id;
    }

    public String getFiscalName() {
        return fiscalName;
    }

    public String getDocumentNumber() {
        return documentNumber;
    }

    public String getClientId() {
        return clientId;
    }

    public DocumentType getDocumentType() {
        return documentType;
    }

    public FiscalAddress getFiscalAddress() {
        return fiscalAddress;
    }

    public String getPhone() {
        return telefono;
    }

    public String getEmail() {
        return email;
    }

    public String getNotes() {
        return observaciones;
    }

    public CustomerRate getRate() {
        return tarifa;
    }

    public BigDecimal getDiscount() {
        return descuento;
    }

    public LocalDate getBirthday() {
        return birthday;
    }

    public CustomerGender getGender() {
        return gender;
    }

    public boolean hasCommercialConsent() {
        return commercialConsent;
    }

    public UUID getPreferredCommercialChannelId() {
        return preferredCommercialChannelId;
    }

    public boolean isActive() {
        return activo;
    }

    public long getVersion() {
        return version;
    }

    public Company getCompany() {
        return company;
    }

    public boolean isCreditEnabled() {
        return creditEnabled;
    }

    public BigDecimal getCreditLimit() {
        return creditLimit;
    }

    public int getPaymentTermDays() {
        return paymentTermDays;
    }

    public boolean isCreditBlocked() {
        return creditBlocked;
    }

    public boolean isBlockOnOverdue() {
        return blockOnOverdue;
    }
}
