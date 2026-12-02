package uk.gov.hmcts.cp.integration;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import uk.gov.hmcts.cp.clients.ResultsClient;
import uk.gov.hmcts.cp.controllers.PcrResultsController;

import java.util.List;
import java.util.UUID;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static java.net.HttpURLConnection.HTTP_OK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static uk.gov.hmcts.cp.filters.tracing.TracingFilter.CORRELATION_ID_KEY;

class TracingIntegrationTest extends IntegrationTestBase {

    private static final String TEST_CORRELATION_ID = "12345678-1234-1234-1234-123456789012";
    private static final String CASE_URN = "ABCD1234567";
    private static final UUID HEARING_ID = UUID.fromString("00000000-0000-0000-0000-000000000011");
    private static final UUID DEFENDANT_ID = UUID.fromString("00000000-0000-0000-0000-000000000022");
    private static final int BACKEND_PORT = 8081;
    private static final String HEARING_DETAILS_PATH = ResultsClient.RESULTS_QUERY_PATH + "/" + HEARING_ID;

    @Autowired
    private ResultsClient resultsClient;

    private final ListAppender<ILoggingEvent> controllerLogs = new ListAppender<>();
    private final Logger controllerLogger = (Logger) LoggerFactory.getLogger(PcrResultsController.class);
    private WireMockServer backend;

    @BeforeEach
    void beforeEach() {
        controllerLogs.start();
        controllerLogger.addAppender(controllerLogs);
        backend = new WireMockServer(WireMockConfiguration.options().port(BACKEND_PORT));
        backend.start();
        WireMock.configureFor("localhost", BACKEND_PORT);
        WireMock.stubFor(WireMock.get(urlEqualTo(HEARING_DETAILS_PATH)).willReturn(aResponse()
                .withStatus(HTTP_OK)
                .withHeader("Content-Type", "application/json")
                .withBody("{}")));
    }

    @AfterEach
    void afterEach() {
        controllerLogger.detachAppender(controllerLogs);
        backend.stop();
        MDC.clear();
    }

    @Test
    void request_with_correlation_id_header_should_echo_it_in_response_and_logs() throws Exception {
        when(pcrResultsService.getPcrHearingResults(any(), any(), any())).thenReturn(List.of());

        final MvcResult result = mockMvc.perform(getPcrHearingResultsRequest()
                        .header(CORRELATION_ID_KEY, TEST_CORRELATION_ID))
                .andExpect(status().isOk())
                .andReturn();

        assertThat(result.getResponse().getHeader(CORRELATION_ID_KEY)).isEqualTo(TEST_CORRELATION_ID);
        assertThat(loggedCorrelationIds()).containsExactly(TEST_CORRELATION_ID);
    }

    @Test
    void request_without_correlation_id_header_should_generate_one_for_response_and_logs() throws Exception {
        when(pcrResultsService.getPcrHearingResults(any(), any(), any())).thenReturn(List.of());

        final MvcResult result = mockMvc.perform(getPcrHearingResultsRequest())
                .andExpect(status().isOk())
                .andReturn();

        final String responseId = result.getResponse().getHeader(CORRELATION_ID_KEY);
        assertThat(responseId).isNotBlank();
        assertThat(loggedCorrelationIds()).containsExactly(responseId);
    }

    @Test
    void request_with_blank_correlation_id_header_should_generate_one_for_response_and_logs() throws Exception {
        when(pcrResultsService.getPcrHearingResults(any(), any(), any())).thenReturn(List.of());

        final MvcResult result = mockMvc.perform(getPcrHearingResultsRequest()
                        .header(CORRELATION_ID_KEY, "   "))
                .andExpect(status().isOk())
                .andReturn();

        final String responseId = result.getResponse().getHeader(CORRELATION_ID_KEY);
        assertThat(responseId).isNotBlank();
        assertThat(loggedCorrelationIds()).containsExactly(responseId);
    }

    @Test
    void backend_call_through_the_rest_client_bean_should_send_the_mdc_correlation_id() {
        MDC.put(CORRELATION_ID_KEY, TEST_CORRELATION_ID);

        resultsClient.getHearingDetails(HEARING_ID);

        WireMock.verify(getRequestedFor(urlEqualTo(HEARING_DETAILS_PATH))
                .withHeader(CORRELATION_ID_KEY, equalTo(TEST_CORRELATION_ID)));
    }

    @Test
    void backend_call_without_a_correlation_id_in_mdc_should_send_a_generated_one() {
        resultsClient.getHearingDetails(HEARING_ID);

        final String generated = MDC.get(CORRELATION_ID_KEY);
        assertThat(generated).isNotBlank();
        WireMock.verify(getRequestedFor(urlEqualTo(HEARING_DETAILS_PATH))
                .withHeader(CORRELATION_ID_KEY, equalTo(generated)));
    }

    private List<String> loggedCorrelationIds() {
        return controllerLogs.list.stream()
                .map(event -> event.getMDCPropertyMap().get(CORRELATION_ID_KEY))
                .toList();
    }

    private MockHttpServletRequestBuilder getPcrHearingResultsRequest() {
        return get("/cases/{caseURN}/hearings/{hearingId}/defendants/{defendantId}",
                CASE_URN, HEARING_ID, DEFENDANT_ID)
                .accept(MediaType.APPLICATION_JSON);
    }
}
