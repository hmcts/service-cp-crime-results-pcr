package uk.gov.hmcts.cp.config;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.slf4j.MDC;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.stereotype.Component;
import uk.gov.hmcts.cp.filters.tracing.UUIDService;

import java.io.IOException;

import static uk.gov.hmcts.cp.filters.tracing.TracingFilter.CORRELATION_ID_KEY;

@Component
@RequiredArgsConstructor
@Slf4j
public class OutboundTracingInterceptor implements ClientHttpRequestInterceptor {

    private final UUIDService uuidService;

    @Override
    public ClientHttpResponse intercept(final HttpRequest request,
                                        final byte[] body,
                                        final ClientHttpRequestExecution execution) throws IOException {
        String correlationId = MDC.get(CORRELATION_ID_KEY);
        if (correlationId == null || correlationId.isBlank()) {
            correlationId = uuidService.randomString();
            MDC.put(CORRELATION_ID_KEY, correlationId);
            log.info("No correlation ID in MDC for {}, generated {}", request.getURI(), correlationId);
        }
        request.getHeaders().set(CORRELATION_ID_KEY, correlationId);
        log.info("Outbound {} correlationId:{}", request.getURI(), correlationId);
        return execution.execute(request, body);
    }
}
