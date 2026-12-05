package com.tpverp.backend.party;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** Durable local-first publication. Customer UUID/code never derive from a matching tax number. */
@Service
public class CustomerIdentityQueue {
    private final JdbcTemplate jdbc;
    private final CustomerRepository customers;
    private final CustomerIdentityCoordinator identities;
    private final TransactionTemplate transactions;
    private final boolean enabled;

    public CustomerIdentityQueue(JdbcTemplate jdbc, CustomerRepository customers,
            CustomerIdentityCoordinator identities, PlatformTransactionManager manager,
            @org.springframework.beans.factory.annotation.Value("${tpv.sync.worker-enabled:false}") boolean enabled) {
        this.jdbc = jdbc; this.customers = customers; this.identities = identities;
        this.transactions = new TransactionTemplate(manager);
        this.enabled = enabled;
    }

    void enqueue(Customer customer, UUID storeId) {
        // Flush the new master before adding its FK-bound queue item; both roll back together.
        customers.flush();
        jdbc.update("""
                insert into customer_identity_queue(customer_id, company_id, store_id)
                values (?, ?, ?) on conflict (customer_id) do update
                set next_attempt_at = now(), last_error = null
                """, customer.getId(), customer.getCompany().getId(), storeId);
    }

    @Scheduled(fixedDelay = 15000, initialDelay = 30000)
    public void publishPending() {
        if (!enabled) return;
        var pending = jdbc.query("""
                select customer_id, company_id, store_id from customer_identity_queue
                where next_attempt_at <= now() order by next_attempt_at limit 20
                """, (row, index) -> new Pending(row.getObject(1, UUID.class),
                        row.getObject(2, UUID.class), row.getObject(3, UUID.class)));
        for (var item : pending) {
            try {
                transactions.executeWithoutResult(status -> {
                    // Match edit/delete lock order; the queue is checked again after locking the master.
                    var customer = customers.findLockedByIdAndCompanyId(item.customerId(), item.companyId()).orElse(null);
                    if (customer == null) return;
                    var available = jdbc.queryForList("""
                            select customer_id from customer_identity_queue
                            where customer_id = ? and next_attempt_at <= now() for update skip locked
                            """, UUID.class, item.customerId());
                    if (available.isEmpty()) return;
                    var identity = new CustomerDocumentIdentity(customer.getDocumentType(), customer.getDocumentNumber());
                    var approval = identities.reserve(item.companyId(), item.storeId(), customer, identity, customer);
                    identities.complete(approval, customer);
                    acknowledge(item.customerId());
                });
            } catch (CustomerIdentityException failure) {
                defer(item, failure.getMessage());
                if (failure.status() == org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE) break;
            } catch (RuntimeException failure) {
                // Do not copy upstream data or credentials into the diagnostic field.
                defer(item, "CUSTOMER_IDENTITY_RETRY");
            }
        }
    }

    void acknowledge(UUID customerId) {
        jdbc.update("delete from customer_identity_queue where customer_id = ?", customerId);
    }

    private void defer(Pending item, String code) {
        jdbc.update("""
                update customer_identity_queue set next_attempt_at = now() + interval '1 minute', last_error = ?
                where customer_id = ? and company_id = ?
                """, code, item.customerId(), item.companyId());
    }

    private record Pending(UUID customerId, UUID companyId, UUID storeId) { }
}
