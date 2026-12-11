package uk.gov.hmcts.cp.filters.tracing;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class CorrelationIdTest {

    @ParameterizedTest
    @ValueSource(strings = {
        "inbound.correlation_id-0123456789AB",
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
    })
    void value_meeting_the_rule_should_be_valid(final String value) {
        assertThat(CorrelationId.isValid(value)).isTrue();
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {
        "   ",
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
        "has spaces but is long enough to pass",
        "line\nbreak but long enough to pass ok"
    })
    void value_breaking_the_rule_should_be_invalid(final String value) {
        assertThat(CorrelationId.isValid(value)).isFalse();
    }

    @Test
    void generated_uuid_should_be_valid() {
        assertThat(CorrelationId.isValid(UUID.randomUUID().toString())).isTrue();
    }
}
