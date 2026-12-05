package com.tpverp.backend.party;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Comparator;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.domain.PageRequest;

@Service
public class CustomerService {

    private final CustomerRepository customers;
    private final MemberBalanceMovementRepository movements;
    private final PartyContext context;
    private final PartyCodeAllocator codes;
    private final MemberRepository members;
    private final MemberLoyaltyService memberLoyalty;
    private final Clock clock;
    private final CustomerIdentityCoordinator identities;
    private CustomerAddressBookService addressBooks;
    private CustomerIdentityQueue identityQueue;

    @org.springframework.beans.factory.annotation.Autowired
    void setIdentityQueue(CustomerIdentityQueue identityQueue) { this.identityQueue = identityQueue; }

    private void queueIdentity(Customer customer, UUID storeId) {
        if (identityQueue != null) identityQueue.enqueue(customer, storeId);
    }

    @org.springframework.beans.factory.annotation.Autowired
    void setAddressBooks(CustomerAddressBookService addressBooks) { this.addressBooks = addressBooks; }

    public CustomerService(
            CustomerRepository customers,
            MemberBalanceMovementRepository movements,
            PartyContext context,
            PartyCodeAllocator codes,
            MemberRepository members,
            MemberLoyaltyService memberLoyalty,
            Clock clock, CustomerIdentityCoordinator identities) {
        this.customers = customers;
        this.movements = movements;
        this.context = context;
        this.codes = codes;
        this.members = members;
        this.memberLoyalty = memberLoyalty;
        this.clock = clock;
        this.identities = identities;
    }

    @Transactional(readOnly = true)
    public List<CustomerView> list() {
        return customers.findByCompanyIdOrderByFiscalName(context.currentCompany().getId())
                .stream().map(this::view).toList();
    }

    @Transactional(readOnly = true)
    public CustomerView get(UUID id) {
        return view(customer(id));
    }

    @Transactional(readOnly = true)
    public List<SaleCustomerSearchView> searchSaleOptions(String query, int limit) {
        String normalized = query == null ? "" : query.trim();
        int safeLimit = Math.max(1, Math.min(limit, 50));
        UUID companyId = context.currentCompany().getId();
        List<Customer> matches = customers.searchSaleOptions(
                companyId, normalized, PageRequest.of(0, safeLimit));
        if (matches.isEmpty()) return List.of();
        List<UUID> ids = matches.stream().map(Customer::getId).toList();
        Map<UUID, Member> membersByCustomer = members
                .findByCompanyIdAndCustomerIdIn(companyId, ids).stream()
                .collect(Collectors.toMap(member -> member.getCustomer().getId(), Function.identity()));
        Map<UUID, CustomerRepository.CustomerDebtSummary> debtsByCustomer = customers
                .debtSummaries(ids, LocalDate.now(clock)).stream()
                .collect(Collectors.toMap(CustomerRepository.CustomerDebtSummary::getCustomerId, Function.identity()));
        return matches.stream()
                .map(customer -> SaleCustomerSearchView.from(
                        customer, membersByCustomer.get(customer.getId()), debtsByCustomer.get(customer.getId())))
                .toList();
    }

    @Transactional
    public CustomerView create(CustomerCommand command) {
        var company = context.currentCompany();
        var store = context.currentStore();
        var identity = masterDocument(command);
        ensureUnique(company.getId(), identity.canonicalNumber(), null);
        if (command.member()) ensureUniqueMemberNumber(company.getId(), command.numMember(), null);
        // Validate the local profile before consuming its immutable code.
        var candidate = newCustomer(UUID.randomUUID(), company, command, identity);
        // Individual and batch creation use the same code allocator.
        var clientCode = codes.nextClient(store);
        var memberCode = command.member() ? codes.nextMember(store) : null;
        candidate.assignClientCode(store.getId(), clientCode);
        // A master is local-first. Central association is a separate explicit operation.
        var customer = customers.save(candidate);
        queueIdentity(customer, store.getId());
        Member member = null;
        if (command.member()) {
            member = new Member(customer, memberCode, LocalDate.now(clock));
            member.assignMemberStore(store.getId());
            member.setNumMember(command.numMember());
            member = members.save(member);
            memberLoyalty.activateMember(member);
        }
        return view(customer, member);
    }

    @Transactional
    public List<CustomerView> createBatch(List<CustomerCommand> commands) {
        if (commands == null || commands.isEmpty()) {
            return List.of();
        }
        var company = context.currentCompany();
        var store = context.currentStore();
        commands.forEach(this::rejectDirectMemberCreation);
        commands.forEach(CustomerService::masterDocument);
        List<CustomerCommand> ordered = commands.stream()
                .sorted(Comparator.comparing(
                        command -> PartyValues.document(command.documentNumber()), Comparator.nullsLast(Comparator.naturalOrder())))
                .toList();
        var numbers = new java.util.HashSet<String>();
        ordered.forEach(command -> {
            var identity = masterDocument(command);
            if (identity.canonicalNumber() != null && !numbers.add(identity.canonicalNumber())) throw CustomerIdentityException.duplicate();
            ensureUnique(company.getId(), identity.canonicalNumber(), null);
            newCustomer(UUID.randomUUID(), company, command, identity);
        });
        List<String> reservedCodes = codes.nextClients(store, ordered.size());
        var pending = new java.util.ArrayList<Customer>(ordered.size());
        for (int index = 0; index < ordered.size(); index++) {
            CustomerCommand command = ordered.get(index);
            var identity = masterDocument(command);
            var candidate = newCustomer(UUID.randomUUID(), company, command, identity);
            candidate.assignClientCode(store.getId(), reservedCodes.get(index));
            pending.add(candidate);
        }
        List<Customer> saved = customers.saveAll(pending);
        saved.forEach(customer -> queueIdentity(customer, store.getId()));
        return saved.stream().map(this::view).toList();
    }

    @Transactional
    public CustomerView update(UUID id, CustomerCommand command) {
        Customer customer = customers.findLockedByIdAndCompanyId(id, context.currentCompany().getId())
                .orElseThrow(() -> new IllegalArgumentException("Cliente no encontrado"));
        var previousAddresses = customer.getAddresses();
        var requestedAddresses = CustomerAddressBookService.prepareUpdate(customer,
                command.addresses(), command.expectedVersion(), command.address(), command.phone(), command.email(), command.notes());
        var identity = masterDocument(command);
        DocumentType canonicalType = identity.canonicalType();
        String canonicalNumber = identity.canonicalNumber();
        boolean identityChanged = canonicalType != customer.getDocumentType()
                || !java.util.Objects.equals(canonicalNumber, PartyValues.document(customer.getDocumentNumber()));
        if (identityChanged) ensureUnique(context.currentCompany().getId(), canonicalNumber, id);
        ensureUniqueMemberNumber(context.currentCompany().getId(), command.numMember(), id);
        Member member = members.findByCustomerIdAndCompanyId(id, context.currentCompany().getId())
                .orElse(null);
        customer.update(
                command.fiscalName(), canonicalType, canonicalNumber,
                command.address(), command.phone(), command.email(), command.notes(),
                CustomerRate.VENTA, command.discount());
        customer.updateProfile(
                command.birthday(), command.gender(), command.commercialConsent(),
                command.preferredCommercialChannelId());
        customer.replaceAddresses(requestedAddresses);
        if (addressBooks != null && !previousAddresses.equals(requestedAddresses)) {
            addressBooks.enqueue(customer);
        }
        applyCreditConfiguration(customer, command, false);
        if (command.member()) {
            if (member == null) {
                var store = context.currentStore();
                member = new Member(customer, codes.nextMember(store), LocalDate.now(clock));
                member.assignMemberStore(store.getId());
                members.save(member);
                memberLoyalty.activateMember(member);
            } else {
                if (!member.isActive()) {
                    memberLoyalty.activateMember(member);
                }
            }
            member.setNumMember(command.numMember());
        } else if (member != null && member.isActive()) {
            memberLoyalty.deactivateMember(member);
        }
        queueIdentity(customer, context.currentStore().getId());
        customers.flush(); // Return the committed optimistic version used by subsequent address edits.
        return view(customer, member);
    }

    /** Explicit backfill of an existing local customer; never links to somebody else's central record by NIF. */
    @Transactional
    public CustomerView registerIdentity(UUID id) {
        var company = context.currentCompany();
        var customer = customers.findLockedByIdAndCompanyId(id, company.getId())
                .orElseThrow(() -> new IllegalArgumentException("Cliente no encontrado"));
        CustomerDocumentIdentity identity;
        try { identity = new CustomerDocumentIdentity(customer.getDocumentType(), customer.getDocumentNumber()); }
        catch (IllegalArgumentException exception) { throw CustomerIdentityException.invalid(); }
        ensureUnique(company.getId(), identity.canonicalNumber(), id);
        var approval = identities.reserve(company.getId(), context.currentStore().getId(), customer, identity, customer);
        identities.complete(approval, customer);
        return view(customer);
    }

    private record MasterDocument(DocumentType canonicalType, String canonicalNumber) { }

    private static MasterDocument masterDocument(CustomerCommand command) {
        String number = PartyValues.document(command.documentNumber());
        DocumentType type = number == null || command.documentType() == null ? null
                : CustomerDocumentIdentity.canonicalType(command.documentType());
        return new MasterDocument(type, number);
    }

    private static Customer newCustomer(UUID id, com.tpverp.backend.organization.Company company,
            CustomerCommand command, MasterDocument identity) {
        var customer = new Customer(id, company, command.fiscalName(), identity.canonicalType(), identity.canonicalNumber(),
                command.address(), command.phone(), command.email(), command.notes(), CustomerRate.VENTA, command.discount());
        customer.updateProfile(command.birthday(), command.gender(), command.commercialConsent(), command.preferredCommercialChannelId());
        applyCreditConfiguration(customer, command, true);
        customer.replaceAddresses(command.addresses() == null ? customer.getAddresses() : command.addresses());
        return customer;
    }

    @Transactional
    public void deactivate(UUID id) {
        customer(id).deactivate();
    }

    @Transactional
    public void activate(UUID id) {
        customer(id).activate();
    }

    @Transactional
    public CustomerView activateMember(UUID id) {
        Customer customer = customer(id);
        if (!customer.isActive()) {
            throw new IllegalStateException("message.member.customer_inactive");
        }
        Member member = members.findByCustomerIdAndCompanyId(id, context.currentCompany().getId())
                .orElseGet(() -> {
                    var store = context.currentStore();
                    var created = new Member(customer, codes.nextMember(store), LocalDate.now(clock));
                    created.assignMemberStore(store.getId());
                    return members.save(created);
                });
        if (!member.isActive()) {
            memberLoyalty.activateMember(member);
        } else if (member.getMemberCategory() == null) {
            memberLoyalty.activateMember(member);
        }
        return view(customer, member);
    }

    @Transactional
    public CustomerView deactivateMember(UUID id) {
        Customer customer = customer(id);
        members.findByCustomerIdAndCompanyId(id, context.currentCompany().getId())
                .filter(Member::isActive)
                .ifPresent(memberLoyalty::deactivateMember);
        return view(customer);
    }

    @Transactional
    public void delete(UUID id) {
        Customer customer = customer(id);
        if (movements.existsByCustomerId(id) || customers.hasDocumentHistory(id)) {
            throw new IllegalStateException("El cliente tiene historial y no se puede eliminar");
        }
        customers.delete(customer);
    }

    @Transactional(readOnly = true)
    public CustomerView validateFiscalData(UUID id) {
        Customer customer = customer(id);
        if (!customer.hasCompleteFiscalData()) {
            throw new IllegalStateException("El cliente no tiene datos fiscales completos");
        }
        return view(customer);
    }

    @Transactional
    public BalanceView moveBalance(UUID id, BigDecimal amount, String reason) {
        Customer customer = customer(id);
        Member member = members.findByCustomerIdAndCompanyId(id, context.currentCompany().getId())
                .orElseThrow(() -> new IllegalStateException("Solo los clientes MEMBER tienen saldo"));
        member.applyBalance(amount);
        var movement = movements.save(new MemberBalanceMovement(
                customer, context.currentUser(), null, amount, reason,
                Instant.now(clock), null));
        return new BalanceView(
                movement.getId(), movement.getAmount(), movement.getReason(),
                movement.getCreatedAt(), member.getMemberBalance());
    }

    @Transactional(readOnly = true)
    public List<BalanceView> balanceMovements(UUID id) {
        Customer customer = customer(id);
        Member member = members.findByCustomerIdAndCompanyId(id, context.currentCompany().getId())
                .orElseThrow(() -> new IllegalStateException("Solo los clientes MEMBER tienen saldo"));
        return movements.findByCustomerIdOrderByCreatedAtDesc(id).stream()
                .map(value -> new BalanceView(
                        value.getId(), value.getAmount(), value.getReason(),
                        value.getCreatedAt(), member.getMemberBalance()))
                .toList();
    }

    private Customer customer(UUID id) {
        return customers.findByIdAndCompanyId(id, context.currentCompany().getId())
                .orElseThrow(() -> new IllegalArgumentException("Cliente no encontrado"));
    }

    private void rejectDirectMemberCreation(CustomerCommand command) {
        if (command.member()) {
            throw new IllegalArgumentException("message.member.customer_must_exist");
        }
    }

    private void ensureUnique(UUID companyId, String number, UUID currentId) {
        if (number == null) return;
        customers.findByCompanyAndNormalizedDocument(companyId, number)
                .filter(value -> !value.getId().equals(currentId))
                .ifPresent(value -> {
                    throw CustomerIdentityException.duplicate();
                });
    }

    private void ensureUniqueMemberNumber(UUID companyId, String number, UUID currentId) {
        String normalized = PartyValues.optional(number);
        if (normalized == null) {
            return;
        }
        members.findByCompanyIdAndNumMember(companyId, normalized)
                .filter(value -> !value.getCustomer().getId().equals(currentId))
                .ifPresent(value -> {
                    throw new IllegalArgumentException("Ya existe ese numero de member");
                });
    }

    private CustomerView view(Customer customer) {
        return view(customer, members.findByCustomerId(customer.getId()).orElse(null));
    }

    private CustomerView view(Customer customer, Member member) {
        var credit = creditSummary(customer);
        return CustomerView.from(customer, member, credit);
    }

    private CreditSummary creditSummary(Customer customer) {
        var outstanding = money(customers.outstandingDebt(customer.getId()));
        var overdue = money(customers.overdueDebt(customer.getId(), LocalDate.now(clock)));
        var available = customer.getCreditLimit() == null ? null
                : money(customer.getCreditLimit().subtract(outstanding));
        return new CreditSummary(outstanding, overdue, available);
    }

    private static BigDecimal money(BigDecimal value) {
        return (value == null ? BigDecimal.ZERO : value)
                .setScale(2, java.math.RoundingMode.HALF_UP);
    }

    private static void applyCreditConfiguration(
            Customer customer, CustomerCommand command, boolean creating) {
        customer.configureCredit(
                command.creditEnabled() == null
                        ? creating || customer.isCreditEnabled() : command.creditEnabled(),
                command.creditLimitSpecified() ? command.creditLimit() : customer.getCreditLimit(),
                command.paymentTermDays() == null
                        ? (creating ? 30 : customer.getPaymentTermDays()) : command.paymentTermDays(),
                command.creditBlocked() == null
                        ? (!creating && customer.isCreditBlocked()) : command.creditBlocked(),
                command.blockOnOverdue() == null
                        ? (!creating && customer.isBlockOnOverdue()) : command.blockOnOverdue());
    }

    public record CustomerCommand(
            String fiscalName,
            DocumentType documentType,
            String documentNumber,
            FiscalAddress address,
            String phone,
            String email,
            String notes,
            BigDecimal discount,
            boolean member,
            String numMember,
            LocalDate birthday,
            CustomerGender gender,
            boolean commercialConsent,
            UUID preferredCommercialChannelId,
            Boolean creditEnabled,
            BigDecimal creditLimit,
            boolean creditLimitSpecified,
            Integer paymentTermDays,
            Boolean creditBlocked,
            Boolean blockOnOverdue,
            List<CustomerAddressEntry> addresses,
            Long expectedVersion) {

        public CustomerCommand(String fiscalName, DocumentType documentType, String documentNumber,
                FiscalAddress address, String phone, String email, String notes, BigDecimal discount,
                boolean member, String numMember, LocalDate birthday, CustomerGender gender,
                boolean commercialConsent, UUID preferredCommercialChannelId, Boolean creditEnabled,
                BigDecimal creditLimit, boolean creditLimitSpecified, Integer paymentTermDays,
                Boolean creditBlocked, Boolean blockOnOverdue) {
            this(fiscalName, documentType, documentNumber, address, phone, email, notes, discount,
                    member, numMember, birthday, gender, commercialConsent, preferredCommercialChannelId,
                    creditEnabled, creditLimit, creditLimitSpecified, paymentTermDays, creditBlocked,
                    blockOnOverdue, null, null);
        }

        public CustomerCommand(
                String fiscalName,
                DocumentType documentType,
                String documentNumber,
                FiscalAddress address,
                String phone,
                String email,
                String notes,
                BigDecimal discount,
                boolean member,
                String numMember,
                LocalDate birthday,
                CustomerGender gender,
                boolean commercialConsent,
                UUID preferredCommercialChannelId) {
            this(fiscalName, documentType, documentNumber, address, phone, email, notes,
                    discount, member, numMember, birthday, gender, commercialConsent,
                    preferredCommercialChannelId, null, null, false, null, null, null);
        }

        public CustomerCommand(
                String fiscalName,
                DocumentType documentType,
                String documentNumber,
                FiscalAddress address,
                String phone,
                String email,
                String notes,
                BigDecimal discount,
                boolean member,
                String numMember) {
            this(fiscalName, documentType, documentNumber, address, phone, email, notes,
                    discount, member, numMember, null, null, false, null,
                    null, null, false, null, null, null);
        }
    }

    public record CustomerView(
            UUID id,
            long version,
            String clientId,
            String fiscalName,
            DocumentType documentType,
            String documentNumber,
            FiscalAddress address,
            String phone,
            String email,
            String notes,
            CustomerRate rate,
            BigDecimal discount,
            boolean isMember,
            String memberCategoryName,
            BigDecimal memberDiscountPercent,
            UUID memberUuid,
            String memberId,
            String numMember,
            LocalDate memberSince,
            BigDecimal balance,
            LocalDate birthday,
            CustomerGender gender,
            boolean commercialConsent,
            UUID preferredCommercialChannelId,
            boolean active,
            boolean fiscalDataComplete,
            boolean creditEnabled,
            BigDecimal creditLimit,
            int paymentTermDays,
            boolean creditBlocked,
            boolean blockOnOverdue,
            BigDecimal outstandingDebt,
            BigDecimal overdueDebt,
            BigDecimal availableCredit,
            List<CustomerAddressEntry> addresses,
            Long addressBookRevision,
            String addressSyncStatus) {

        static CustomerView from(Customer customer, Member member, CreditSummary credit) {
            boolean activeMember = member != null && member.isActive();
            var category = activeMember ? member.getMemberCategory() : null;
            var memberDiscount = category != null && category.isActive() && category.isDiscountEnabled()
                    ? category.getDiscountPercent()
                    : BigDecimal.ZERO.setScale(2);
            return new CustomerView(
                    customer.getId(), customer.getVersion(), customer.getClientId(), customer.getFiscalName(),
                    customer.getDocumentType() == null ? null : CustomerDocumentIdentity.canonicalType(customer.getDocumentType()),
                    customer.getDocumentNumber(), customer.getFiscalAddress(),
                    customer.getPhone(), customer.getEmail(), customer.getNotes(),
                    activeMember ? CustomerRate.MEMBER : customer.getRate(),
                    customer.getDiscount(), activeMember,
                    category == null ? null : category.getName(), memberDiscount,
                    member == null ? null : member.getId(),
                    member == null ? null : member.getMemberId(),
                    member == null ? null : member.getNumMember(),
                    member == null ? null : member.getMemberSince(),
                    member == null ? BigDecimal.ZERO.setScale(2) : member.getMemberBalance(),
                    customer.getBirthday(), customer.getGender(),
                    customer.hasCommercialConsent(), customer.getPreferredCommercialChannelId(),
                    customer.isActive(), customer.hasCompleteFiscalData(),
                    customer.isCreditEnabled(), customer.getCreditLimit(),
                    customer.getPaymentTermDays(), customer.isCreditBlocked(),
                    customer.isBlockOnOverdue(), credit.outstandingDebt(),
                    credit.overdueDebt(), credit.availableCredit(), customer.getAddresses(),
                    customer.getAddressBookRevision(), customer.getAddressSyncStatus());
        }
    }

    private record CreditSummary(
            BigDecimal outstandingDebt,
            BigDecimal overdueDebt,
            BigDecimal availableCredit) {}

    public record SaleCustomerSearchView(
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

        static SaleCustomerSearchView from(
                Customer customer,
                Member member,
                CustomerRepository.CustomerDebtSummary debt) {
            boolean activeMember = member != null && member.isActive();
            MemberCategory category = activeMember ? member.getMemberCategory() : null;
            BigDecimal categoryDiscount = category != null
                    && category.isActive() && category.isDiscountEnabled()
                    ? category.getDiscountPercent() : BigDecimal.ZERO.setScale(2);
            BigDecimal outstanding = money(debt == null ? null : debt.getOutstandingDebt());
            return new SaleCustomerSearchView(
                    customer.getId(), customer.getClientId(), customer.getFiscalName(),
                    customer.getDocumentNumber(), customer.isActive(), activeMember,
                    category == null ? null : category.getName(), categoryDiscount,
                    member == null ? BigDecimal.ZERO.setScale(2) : member.getMemberBalance(),
                    customer.isCreditEnabled(), customer.getCreditLimit(),
                    customer.getPaymentTermDays(), customer.isCreditBlocked(),
                    customer.isBlockOnOverdue(), outstanding,
                    money(debt == null ? null : debt.getOverdueDebt()),
                    customer.getCreditLimit() == null ? null
                            : money(customer.getCreditLimit().subtract(outstanding)), customer.getAddresses());
        }
    }

    public record BalanceView(
            UUID id,
            BigDecimal amount,
            String reason,
            Instant createdAt,
            BigDecimal balance) {
    }
}
