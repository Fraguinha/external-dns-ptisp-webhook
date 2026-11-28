package com.fraguinha.externaldns.ptisp.client;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.test.web.client.match.MockRestRequestMatchers;
import org.springframework.test.web.client.response.MockRestResponseCreators;
import org.springframework.web.client.RestClient;

import com.fraguinha.externaldns.ptisp.exception.PtispApiException;
import com.fraguinha.externaldns.ptisp.model.PtispDTO;

class PtispClientTest {

    private PtispClient ptispClient;
    private MockRestServiceServer mockServer;

    @BeforeEach
    void setUp() {
        final RestClient.Builder builder = RestClient.builder();
        this.mockServer = MockRestServiceServer.bindTo(builder).build();
        this.ptispClient = new PtispClient("test@email.com", builder.build());
    }

    @Test
    void listRecordsCallsCorrectUri() {
        final String jsonResponse = """
                {
                  "result": "ok",
                  "records": [
                    { "line": "1", "name": "test.com", "type": "A", "address": "1.2.3.4" }
                  ]
                }
                """;

        this.mockServer.expect(MockRestRequestMatchers.requestTo("/parking/example.com/dns/list"))
                .andExpect(MockRestRequestMatchers.method(HttpMethod.GET))
                .andRespond(MockRestResponseCreators.withSuccess(jsonResponse, MediaType.APPLICATION_JSON));

        final PtispDTO.ListResponse response = this.ptispClient.listRecords("example.com").orElseThrow();

        Assertions.assertEquals("ok", response.result());
        Assertions.assertEquals(1, response.records().size());
        Assertions.assertEquals("1.2.3.4", response.records().get(0).address());
    }

    @Test
    void addRecordCallsCorrectUri() {
        this.mockServer.expect(MockRestRequestMatchers.requestTo("/parking/example.com/dns/add"))
                .andExpect(MockRestRequestMatchers.method(HttpMethod.POST))
                .andRespond(MockRestResponseCreators.withSuccess());

        final PtispDTO dto = new PtispDTO(null, "test.com.", "A", "IN", 300L, "1.2.3.4", null, null);
        this.ptispClient.addRecord("example.com", dto);

        this.mockServer.verify();
    }

    @Test
    void editRecordCallsCorrectUri() {
        this.mockServer.expect(MockRestRequestMatchers.requestTo("/parking/example.com/dns/line123/edit"))
                .andExpect(MockRestRequestMatchers.method(HttpMethod.POST))
                .andRespond(MockRestResponseCreators.withSuccess(
                        "{\"result\":\"ok\",\"message\":\"dns record updated\"}", MediaType.APPLICATION_JSON));

        final PtispDTO dto = new PtispDTO(null, "example.com.", "A", "IN", 300L, "5.6.7.8", null, null);
        this.ptispClient.editRecord("example.com", "line123", dto);

        this.mockServer.verify();
    }

    @Test
    void editRecordThrowsWhenPtispReportsNokWithHttp200() {
        this.mockServer.expect(MockRestRequestMatchers.requestTo("/parking/example.com/dns/line123/edit"))
                .andExpect(MockRestRequestMatchers.method(HttpMethod.POST))
                .andRespond(MockRestResponseCreators.withSuccess(
                        "{\"result\":\"nok\",\"message\":\"invalid record\"}", MediaType.APPLICATION_JSON));

        final PtispDTO dto = new PtispDTO(null, "example.com.", "A", "IN", 300L, "5.6.7.8", null, null);

        final PtispApiException error = Assertions.assertThrows(PtispApiException.class,
                () -> this.ptispClient.editRecord("example.com", "line123", dto));
        Assertions.assertTrue(error.getMessage().contains("invalid record"));
    }

    @Test
    void deleteRecordCallsCorrectUri() {
        this.mockServer.expect(MockRestRequestMatchers.requestTo("/parking/example.com/dns/line123/delete"))
                .andExpect(MockRestRequestMatchers.method(HttpMethod.POST))
                .andRespond(MockRestResponseCreators.withSuccess());

        this.ptispClient.deleteRecord("example.com", "line123");

        this.mockServer.verify();
    }

    @Test
    void addRecordThrowsWhenPtispReportsNokWithHttp200() {
        this.mockServer.expect(MockRestRequestMatchers.requestTo("/parking/example.com/dns/add"))
                .andExpect(MockRestRequestMatchers.method(HttpMethod.POST))
                .andRespond(MockRestResponseCreators.withSuccess(
                        "{\"result\":\"nok\",\"message\":\"quota exceeded\"}", MediaType.APPLICATION_JSON));

        final PtispDTO dto = new PtispDTO(null, "test.com.", "A", "IN", 300L, "1.2.3.4", null, null);

        final PtispApiException error = Assertions.assertThrows(PtispApiException.class,
                () -> this.ptispClient.addRecord("example.com", dto));
        Assertions.assertTrue(error.getMessage().contains("quota exceeded"));
    }

    @Test
    void deleteRecordThrowsWhenPtispReportsNokWithHttp200() {
        this.mockServer.expect(MockRestRequestMatchers.requestTo("/parking/example.com/dns/line123/delete"))
                .andExpect(MockRestRequestMatchers.method(HttpMethod.POST))
                .andRespond(MockRestResponseCreators.withSuccess(
                        "{\"result\":\"nok\",\"message\":\"no such line\"}", MediaType.APPLICATION_JSON));

        Assertions.assertThrows(PtispApiException.class,
                () -> this.ptispClient.deleteRecord("example.com", "line123"));
    }

    @Test
    void listRecordsRetriesUntilSuccess() {
        this.mockServer.expect(MockRestRequestMatchers.requestTo("/parking/example.com/dns/list"))
                .andRespond(MockRestResponseCreators.withServerError());
        this.mockServer.expect(MockRestRequestMatchers.requestTo("/parking/example.com/dns/list"))
                .andRespond(MockRestResponseCreators.withSuccess(
                        "{\"result\":\"ok\",\"records\":[]}", MediaType.APPLICATION_JSON));

        final PtispDTO.ListResponse response = this.ptispClient.listRecords("example.com").orElseThrow();

        Assertions.assertTrue(response.isOk());
        this.mockServer.verify();
    }

    @Test
    void listRecordsThrowsAfterExhaustingRetries() {
        for (int i = 0; i < 3; i++) {
            this.mockServer.expect(MockRestRequestMatchers.requestTo("/parking/example.com/dns/list"))
                    .andRespond(MockRestResponseCreators.withServerError());
        }

        Assertions.assertThrows(PtispApiException.class, () -> this.ptispClient.listRecords("example.com"));
        this.mockServer.verify();
    }

    @Test
    void listRecordsDoesNotRetryOnceResultIsOk() {
        this.mockServer.expect(MockRestRequestMatchers.requestTo("/parking/example.com/dns/list"))
                .andRespond(MockRestResponseCreators.withSuccess(
                        "{\"result\":\"ok\",\"records\":[]}", MediaType.APPLICATION_JSON));

        this.ptispClient.listRecords("example.com");

        this.mockServer.verify();
    }
}
