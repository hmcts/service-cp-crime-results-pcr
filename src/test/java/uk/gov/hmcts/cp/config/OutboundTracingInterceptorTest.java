package uk.gov.hmcts.cp.config;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.mock.http.client.MockClientHttpRequest;
import org.springframework.mock.http.client.MockClientHttpResponse;
import uk.gov.hmcts.cp.filters.tracing.UUIDService;

import java.io.IOException;
import java.net.URI;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static uk.gov.hmcts.cp.filters.tracing.TracingFilter.CORRELATION_ID_KEY;

class OutboundTracingInterceptorTest {

    private static final String MDC_ID = "mdc-correlation-id";
    private static final String GENERATED_ID = "11111111-2222-3333-4444-555555555555";

    private final UUIDService uuidService = mock(UUIDService.class);
    private final OutboundTracingInterceptor interceptor = new OutboundTracingInterceptor(uuidService);
    private final MockClientHttpRequest request = new MockClientHttpRequest(HttpMethod.GET,
            URI.create("http://backend.test/results-query-api/query/api/rest/results/hearingDetails/internal/1"));
    private final ClientHttpRequestExecution execution =
            (req, body) -> new MockClientHttpResponse(new byte[0], HttpStatus.OK);

    @AfterEach
    void afterEach() {
        MDC.clear();
    }

    @Test
    void correlation_id_in_mdc_should_be_sent_on_the_outbound_request() throws IOException {
        MDC.put(CORRELATION_ID_KEY, MDC_ID);

        interceptor.intercept(request, new byte[0], execution);

        assertThat(request.getHeaders().get(CORRELATION_ID_KEY)).containsExactly(MDC_ID);
        verifyNoInteractions(uuidService);
    }

    @Test
    void empty_mdc_should_generate_send_and_keep_a_correlation_id() throws IOException {
        when(uuidService.randomString()).thenReturn(GENERATED_ID);

        interceptor.intercept(request, new byte[0], execution);

        assertThat(request.getHeaders().get(CORRELATION_ID_KEY)).containsExactly(GENERATED_ID);
        assertThat(MDC.get(CORRELATION_ID_KEY)).isEqualTo(GENERATED_ID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void blank_mdc_value_should_generate_send_and_keep_a_correlation_id(final String blank) throws IOException {
        MDC.put(CORRELATION_ID_KEY, blank);
        when(uuidService.randomString()).thenReturn(GENERATED_ID);

        interceptor.intercept(request, new byte[0], execution);

        assertThat(request.getHeaders().get(CORRELATION_ID_KEY)).containsExactly(GENERATED_ID);
        assertThat(MDC.get(CORRELATION_ID_KEY)).isEqualTo(GENERATED_ID);
    }

    @Test
    void existing_outbound_header_should_be_replaced_not_duplicated() throws IOException {
        MDC.put(CORRELATION_ID_KEY, MDC_ID);
        request.getHeaders().add(CORRELATION_ID_KEY, "stale-value");

        interceptor.intercept(request, new byte[0], execution);

        assertThat(request.getHeaders().get(CORRELATION_ID_KEY)).containsExactly(MDC_ID);
    }
}
