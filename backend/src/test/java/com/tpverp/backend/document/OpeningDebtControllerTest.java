package com.tpverp.backend.document;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

class OpeningDebtControllerTest {
    @ParameterizedTest
    @ValueSource(strings = {"customers", "suppliers"})
    void acceptsOptionalPartyContextOnListAndPayments(String partyType) throws Exception {
        var service = mock(OpeningDebtService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new OpeningDebtController(service)).build();
        UUID party = UUID.randomUUID(), document = UUID.randomUUID();
        String path = "/api/v1/opening-debts/" + partyType;
        boolean supplier = "suppliers".equals(partyType);
        mvc.perform(get(path).param("partyId", party.toString()).param("offset", "20").param("limit", "10"))
                .andExpect(status().isOk());
        verify(service).list(supplier, party, 20, 10, null);
        mvc.perform(get(path)).andExpect(status().isOk());
        verify(service).list(supplier, null, 0, 50, null);

        String body = """
                {"requestId":"%s","methodId":"%s","amount":"10.00"}
                """.formatted(UUID.randomUUID(), UUID.randomUUID());
        mvc.perform(post(path + "/" + document + "/payments").param("partyId", party.toString())
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        verify(service).pay(eq(supplier), eq(document), eq(party), any(), isNull());
        mvc.perform(post(path + "/" + document + "/payments")
                .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
        verify(service).pay(eq(supplier), eq(document), isNull(), any(), isNull());
    }

    @ParameterizedTest
    @ValueSource(strings = {"customers", "suppliers"})
    void rejectsMalformedPartyIdBeforeCallingService(String partyType) throws Exception {
        var service = mock(OpeningDebtService.class);
        var mvc = MockMvcBuilders.standaloneSetup(new OpeningDebtController(service)).build();
        String path = "/api/v1/opening-debts/" + partyType;
        mvc.perform(get(path).param("partyId", "invalid")).andExpect(status().isBadRequest());
        mvc.perform(post(path + "/" + UUID.randomUUID() + "/payments").param("partyId", "invalid")
                .contentType(MediaType.APPLICATION_JSON).content("{}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(service);
    }
}
