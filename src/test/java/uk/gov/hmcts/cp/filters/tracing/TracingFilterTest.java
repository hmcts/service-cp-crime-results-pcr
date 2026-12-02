package uk.gov.hmcts.cp.filters.tracing;

import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.util.HashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static uk.gov.hmcts.cp.filters.tracing.TracingFilter.CORRELATION_ID_KEY;

class TracingFilterTest {

    private static final String API_PATH =
            "/cases/ABCD1234567/hearings/00000000-0000-0000-0000-000000000011/defendants/00000000-0000-0000-0000-000000000022";
    private static final String INBOUND_ID = "inbound-correlation-id";
    private static final String GENERATED_ID = "11111111-2222-3333-4444-555555555555";

    private final UUIDService uuidService = mock(UUIDService.class);
    private final TracingFilter filter = new TracingFilter(uuidService);
    private final Map<String, String> mdcDuringChain = new HashMap<>();
    private final FilterChain recordingChain =
            (request, response) -> mdcDuringChain.put(CORRELATION_ID_KEY, MDC.get(CORRELATION_ID_KEY));

    @AfterEach
    void afterEach() {
        MDC.clear();
    }

    @Test
    void present_header_should_be_used_for_mdc_and_response() throws Exception {
        final MockHttpServletRequest request = apiRequest();
        request.addHeader(CORRELATION_ID_KEY, INBOUND_ID);
        final MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, recordingChain);

        assertThat(mdcDuringChain).containsEntry(CORRELATION_ID_KEY, INBOUND_ID);
        assertThat(response.getHeader(CORRELATION_ID_KEY)).isEqualTo(INBOUND_ID);
        verifyNoInteractions(uuidService);
    }

    @Test
    void missing_header_should_generate_one_id_for_mdc_and_response() throws Exception {
        when(uuidService.randomString()).thenReturn(GENERATED_ID);
        final MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(apiRequest(), response, recordingChain);

        assertThat(mdcDuringChain).containsEntry(CORRELATION_ID_KEY, GENERATED_ID);
        assertThat(response.getHeader(CORRELATION_ID_KEY)).isEqualTo(GENERATED_ID);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "   "})
    void blank_header_should_generate_one_id_for_mdc_and_response(final String blank) throws Exception {
        when(uuidService.randomString()).thenReturn(GENERATED_ID);
        final MockHttpServletRequest request = apiRequest();
        request.addHeader(CORRELATION_ID_KEY, blank);
        final MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, recordingChain);

        assertThat(mdcDuringChain).containsEntry(CORRELATION_ID_KEY, GENERATED_ID);
        assertThat(response.getHeader(CORRELATION_ID_KEY)).isEqualTo(GENERATED_ID);
    }

    @Test
    void mdc_should_be_cleared_after_the_request() throws Exception {
        final MockHttpServletRequest request = apiRequest();
        request.addHeader(CORRELATION_ID_KEY, INBOUND_ID);

        filter.doFilter(request, new MockHttpServletResponse(), recordingChain);

        assertThat(MDC.get(CORRELATION_ID_KEY)).isNull();
    }

    @Test
    void mdc_should_be_cleared_when_the_chain_throws() {
        final MockHttpServletRequest request = apiRequest();
        request.addHeader(CORRELATION_ID_KEY, INBOUND_ID);
        final FilterChain failingChain = (req, res) -> {
            throw new IllegalStateException("downstream failure");
        };

        assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(), failingChain))
                .isInstanceOf(IllegalStateException.class);

        assertThat(MDC.get(CORRELATION_ID_KEY)).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"/", "/actuator/health"})
    void untraced_path_should_not_get_a_correlation_id(final String path) throws Exception {
        final MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(new MockHttpServletRequest("GET", path), response, recordingChain);

        assertThat(mdcDuringChain.get(CORRELATION_ID_KEY)).isNull();
        assertThat(response.getHeader(CORRELATION_ID_KEY)).isNull();
        verifyNoInteractions(uuidService);
    }

    private MockHttpServletRequest apiRequest() {
        return new MockHttpServletRequest("GET", API_PATH);
    }
}
