package com.tpverp.backend.document;

import static org.assertj.core.api.Assertions.*;

import com.tpverp.backend.party.CustomerRepository;
import java.time.LocalDate;
import java.util.Collection;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.data.jpa.repository.Query;

class OpeningDebtCreditExposureContractTest {
    @Test void allCreditExposureQueriesIncludeOnlyCustomerOpeningDebtAlongsideExistingSales() throws Exception {
        for (var method : new java.lang.reflect.Method[] {
                CustomerRepository.class.getMethod("outstandingDebt", UUID.class),
                CustomerRepository.class.getMethod("overdueDebt", UUID.class, LocalDate.class),
                CustomerRepository.class.getMethod("debtSummaries", Collection.class, LocalDate.class)}) {
            String sql = method.getAnnotation(Query.class).value();
            assertThat(sql).contains("'APERTURA_DEUDA_CLIENTE'", "sum(importe)", "'PENDIENTE','PARCIAL'")
                    .doesNotContain("APERTURA_DEUDA_PROVEEDOR", "HISTORICO");
        }
    }
}
