package uk.gov.hmcts.cp.filters.tracing;

import java.util.regex.Pattern;

/**
 * The correlation ID header and the rule its value must meet.
 * See https://hmcts.atlassian.net/wiki/spaces/AMP/pages/407765125
 */
public final class CorrelationId {

    public static final String HEADER = "X-Correlation-Id";

    public static final String COMMON_PLATFORM_CORRELATION_ID = "CPPCLIENTCORRELATIONID";

    public static final String PATTERN = "^[A-Za-z0-9._-]{32,64}$";

    private static final Pattern VALID = Pattern.compile(PATTERN);

    private CorrelationId() {
    }

    public static boolean isValid(final String value) {
        return value != null && VALID.matcher(value).matches();
    }
}
