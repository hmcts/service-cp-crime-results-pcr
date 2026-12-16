package uk.gov.hmcts.cp.servicebus.services;

import com.azure.core.util.BinaryData;
import com.azure.messaging.servicebus.ServiceBusClientBuilder;
import com.azure.messaging.servicebus.ServiceBusProcessorClient;
import com.azure.messaging.servicebus.ServiceBusReceivedMessage;
import com.azure.messaging.servicebus.ServiceBusReceivedMessageContext;
import com.azure.messaging.servicebus.ServiceBusMessage;
import com.azure.messaging.servicebus.ServiceBusSenderClient;
import com.azure.messaging.servicebus.models.DeadLetterOptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;
import tools.jackson.databind.ObjectMapper;
import uk.gov.hmcts.cp.exceptions.IncompleteHearingDetailsException;
import uk.gov.hmcts.cp.filters.tracing.UUIDService;
import uk.gov.hmcts.cp.openapi.model.HearingResultedEvent;
import uk.gov.hmcts.cp.openapi.model.HearingResultedEventData;
import uk.gov.hmcts.cp.servicebus.config.ServiceBusProperties;
import uk.gov.hmcts.cp.services.ingestion.ResultsIngestionService;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class HearingResultedServiceBusConsumerTest {

    private static final UUID HEARING_ID = UUID.fromString("00000000-0000-0000-0000-000000000011");
    private static final LocalDate HEARING_DAY = LocalDate.parse("2026-07-23");
    private static final UUID USER_ID = UUID.fromString("00000000-0000-0000-0000-000000000099");
    private static final String GENERATED_CORRELATION_ID = "00000000-0000-0000-0000-000000000077";
    private static final String EXISTING_CORRELATION_ID = "00000000-0000-0000-0000-000000000088";
    private static final String CP_CORRELATION_ID = "00000000-0000-0000-0000-000000000099";
    private static final String CP_PROPERTY_MIXED_CASE = "CppClientCorrelationId";
    private static final int MAX_DELIVERY_COUNT = 10;

    @Mock
    private ServiceBusProvisioningService provisioningService;
    @Mock
    private ServiceBusClientFactory clientFactory;
    @Mock
    private ServiceBusProperties properties;
    @Mock
    private ResultsIngestionService ingestionService;
    @Spy
    private ObjectMapper objectMapper = new ObjectMapper();
    @Mock
    private ServiceBusRetryService retryService;
    @Mock
    private UUIDService uuidService;

    @Mock
    private ServiceBusReceivedMessageContext context;
    @Mock
    private ServiceBusReceivedMessage message;
    @Mock
    private ServiceBusSenderClient senderClient;
    @Mock
    private ServiceBusClientBuilder.ServiceBusProcessorClientBuilder processorClientBuilder;
    @Mock
    private ServiceBusProcessorClient processorClient;

    @Captor
    private ArgumentCaptor<ServiceBusMessage> messageCaptor;
    @Captor
    private ArgumentCaptor<DeadLetterOptions> deadLetterCaptor;

    @Spy
    @InjectMocks
    private HearingResultedServiceBusConsumer consumer;

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(consumer, "maxDeliveryCount", MAX_DELIVERY_COUNT);
    }

    @Test
    void initialise_should_skipEntirely_whenAutoStartProcessorsDisabled() {
        when(properties.isAutoStartProcessors()).thenReturn(false);

        consumer.initialise();

        verify(provisioningService, never()).isServiceBusReady();
        verify(provisioningService, never()).queueExists(any());
        verify(clientFactory, never()).processorClientBuilder();
    }

    @Test
    void initialise_should_provisionAndStartProcessor_whenServiceBusReadyImmediately() {
        when(properties.isAutoStartProcessors()).thenReturn(true);
        when(provisioningService.isServiceBusReady()).thenReturn(true);
        when(provisioningService.queueExists(ServiceBusProperties.QUEUE_NAME)).thenReturn(true);
        givenProcessorBuilder();

        consumer.initialise();

        verify(provisioningService).queueExists(ServiceBusProperties.QUEUE_NAME);
        verify(processorClient).start();
    }

    @Test
    void initialise_should_fetchAndStoreNativeMaxDeliveryCount() {
        when(properties.isAutoStartProcessors()).thenReturn(true);
        when(provisioningService.isServiceBusReady()).thenReturn(true);
        when(provisioningService.queueExists(ServiceBusProperties.QUEUE_NAME)).thenReturn(true);
        when(provisioningService.maxDeliveryCountOf(ServiceBusProperties.QUEUE_NAME)).thenReturn(MAX_DELIVERY_COUNT);
        givenProcessorBuilder();

        consumer.initialise();

        assertThat(ReflectionTestUtils.getField(consumer, "maxDeliveryCount")).isEqualTo(MAX_DELIVERY_COUNT);
    }

    @Test
    void initialise_should_pollUntilReady_beforeCheckingQueue() {
        when(properties.isAutoStartProcessors()).thenReturn(true);
        when(provisioningService.isServiceBusReady()).thenReturn(false, false, true);
        when(provisioningService.queueExists(any())).thenReturn(true);
        givenProcessorBuilder();

        consumer.initialise();

        verify(provisioningService, times(3)).isServiceBusReady();
        verify(provisioningService).queueExists(any());
        verify(processorClient).start();
    }

    @Test
    void initialise_should_propagateException_whenQueueExistsCheckFails() {
        when(properties.isAutoStartProcessors()).thenReturn(true);
        when(provisioningService.isServiceBusReady()).thenReturn(true);
        doThrow(new RuntimeException("boom")).when(provisioningService).queueExists(any());

        assertThatThrownBy(() -> consumer.initialise())
                .isInstanceOf(RuntimeException.class)
                .hasMessage("boom");

        verify(processorClient, never()).start();
    }

    @Test
    void initialise_should_throwIllegalStateException_whenQueueDoesNotExist() {
        when(properties.isAutoStartProcessors()).thenReturn(true);
        when(provisioningService.isServiceBusReady()).thenReturn(true);
        when(provisioningService.queueExists(ServiceBusProperties.QUEUE_NAME)).thenReturn(false);

        assertThatThrownBy(() -> consumer.initialise())
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(ServiceBusProperties.QUEUE_NAME)
                .hasMessageContaining("Terraform");

        verify(clientFactory, never()).processorClientBuilder();
        verify(processorClient, never()).start();
    }

    private void givenProcessorBuilder() {
        when(clientFactory.processorClientBuilder()).thenReturn(processorClientBuilder);
        when(processorClientBuilder.processMessage(any())).thenReturn(processorClientBuilder);
        when(processorClientBuilder.processError(any())).thenReturn(processorClientBuilder);
        when(processorClientBuilder.buildProcessorClient()).thenReturn(processorClient);
    }

    @Test
    void processMessage_should_ingestAndComplete_whenComplete() {
        givenMessage(hearingResultedEventJson(), null);
        givenGeneratedCorrelationId();

        consumer.processMessage(context);

        verify(ingestionService).ingestAndPersistOnce(HEARING_ID, HEARING_DAY);
        verify(context).complete();
        verify(context, never()).abandon();
        verify(context, never()).deadLetter(any());
    }

    @Test
    void processMessage_should_completeAndScheduleFollowUp_whenEventTypeUnrecognizedAndAttemptsRemain() {
        when(properties.getMaxTries()).thenReturn(24);
        givenMessage(unrecognizedEventTypeJson(), null);
        givenGeneratedCorrelationId();
        when(retryService.getNextTryTime(1)).thenReturn(OffsetDateTime.parse("2026-07-28T10:00:02Z"));
        when(clientFactory.senderClient()).thenReturn(senderClient);

        consumer.processMessage(context);

        verify(ingestionService, never()).ingestAndPersistOnce(any(), any());
        verify(context, never()).abandon();
        verify(context, never()).deadLetter(any());
        verify(context).complete();
        verify(senderClient).sendMessage(any());
    }

    @Test
    void processMessage_should_completeAndScheduleFollowUp_whenIngestionThrowsUnexpectedExceptionAndAttemptsRemain() {
        when(properties.getMaxTries()).thenReturn(24);
        givenMessage(hearingResultedEventJson(), null);
        givenGeneratedCorrelationId();
        doThrow(new IllegalStateException("malformed cache payload"))
                .when(ingestionService).ingestAndPersistOnce(HEARING_ID, HEARING_DAY);
        when(retryService.getNextTryTime(1)).thenReturn(OffsetDateTime.parse("2026-07-28T10:00:02Z"));
        when(clientFactory.senderClient()).thenReturn(senderClient);

        consumer.processMessage(context);

        verify(context, never()).abandon();
        verify(context, never()).deadLetter(any());
        verify(context).complete();
        verify(senderClient).sendMessage(any());
    }

    @Test
    void processMessage_should_completeAndScheduleFollowUp_whenIncompleteAndAttemptsRemain() {
        when(properties.getMaxTries()).thenReturn(24);
        givenMessage(hearingResultedEventJson(), 1);
        givenGeneratedCorrelationId();
        doThrow(new IncompleteHearingDetailsException(HEARING_ID))
                .when(ingestionService).ingestAndPersistOnce(HEARING_ID, HEARING_DAY);
        final OffsetDateTime nextTryTime = OffsetDateTime.parse("2026-07-28T10:00:02Z");
        when(retryService.getNextTryTime(1)).thenReturn(nextTryTime);
        when(clientFactory.senderClient()).thenReturn(senderClient);

        consumer.processMessage(context);

        verify(context).complete();
        verify(context, never()).deadLetter(any());
        verify(senderClient).sendMessage(messageCaptor.capture());
        final ServiceBusMessage followUp = messageCaptor.getValue();
        assertThat(followUp.getApplicationProperties().get("attempt")).isEqualTo(2);
        assertThat(followUp.getScheduledEnqueueTime()).isEqualTo(nextTryTime);
        assertThat(followUp.getCorrelationId()).isEqualTo(GENERATED_CORRELATION_ID);
        assertThat(followUp.getTimeToLive()).isEqualTo(Duration.ofHours(24));
    }

    @Test
    void processMessage_should_reuseExistingCorrelationId_whenMessageAlreadyHasOne() {
        when(properties.getMaxTries()).thenReturn(24);
        givenMessage(hearingResultedEventJson(), 1);
        when(message.getCorrelationId()).thenReturn(EXISTING_CORRELATION_ID);
        doThrow(new IncompleteHearingDetailsException(HEARING_ID))
                .when(ingestionService).ingestAndPersistOnce(HEARING_ID, HEARING_DAY);
        when(retryService.getNextTryTime(1)).thenReturn(OffsetDateTime.parse("2026-07-28T10:00:02Z"));
        when(clientFactory.senderClient()).thenReturn(senderClient);

        consumer.processMessage(context);

        verify(senderClient).sendMessage(messageCaptor.capture());
        assertThat(messageCaptor.getValue().getCorrelationId()).isEqualTo(EXISTING_CORRELATION_ID);
    }

    @Test
    void processMessage_should_useCommonPlatformProperty_whenNativeCorrelationIdMissing() {
        when(properties.getMaxTries()).thenReturn(24);
        givenMessage(hearingResultedEventJson(), 1);
        when(message.getApplicationProperties())
                .thenReturn(Map.of("attempt", 1, CP_PROPERTY_MIXED_CASE, CP_CORRELATION_ID));
        givenFollowUpAfterIncompleteHearing();

        consumer.processMessage(context);

        verify(senderClient).sendMessage(messageCaptor.capture());
        assertThat(messageCaptor.getValue().getCorrelationId()).isEqualTo(CP_CORRELATION_ID);
    }

    @Test
    void processMessage_should_preferNativeCorrelationId_whenBothPresent() {
        when(properties.getMaxTries()).thenReturn(24);
        givenMessage(hearingResultedEventJson(), 1);
        when(message.getCorrelationId()).thenReturn(EXISTING_CORRELATION_ID);
        when(message.getApplicationProperties())
                .thenReturn(Map.of("attempt", 1, CP_PROPERTY_MIXED_CASE, CP_CORRELATION_ID));
        givenFollowUpAfterIncompleteHearing();

        consumer.processMessage(context);

        verify(senderClient).sendMessage(messageCaptor.capture());
        assertThat(messageCaptor.getValue().getCorrelationId()).isEqualTo(EXISTING_CORRELATION_ID);
    }

    @Test
    void processMessage_should_generateCorrelationId_whenCommonPlatformPropertyFailsTheRule() {
        when(properties.getMaxTries()).thenReturn(24);
        givenMessage(hearingResultedEventJson(), 1);
        when(message.getApplicationProperties())
                .thenReturn(Map.of("attempt", 1, CP_PROPERTY_MIXED_CASE, "too-short"));
        givenGeneratedCorrelationId();
        givenFollowUpAfterIncompleteHearing();

        consumer.processMessage(context);

        verify(senderClient).sendMessage(messageCaptor.capture());
        assertThat(messageCaptor.getValue().getCorrelationId()).isEqualTo(GENERATED_CORRELATION_ID);
    }

    @Test
    void processMessage_should_generateCorrelationId_whenNativeCorrelationIdFailsTheRule() {
        when(properties.getMaxTries()).thenReturn(24);
        givenMessage(hearingResultedEventJson(), 1);
        when(message.getCorrelationId()).thenReturn("too-short");
        givenGeneratedCorrelationId();
        givenFollowUpAfterIncompleteHearing();

        consumer.processMessage(context);

        verify(senderClient).sendMessage(messageCaptor.capture());
        assertThat(messageCaptor.getValue().getCorrelationId()).isEqualTo(GENERATED_CORRELATION_ID);
    }

    @Test
    void processMessage_should_deadLetter_whenIncompleteAndAttemptsExhausted() {
        when(properties.getMaxTries()).thenReturn(24);
        givenMessage(hearingResultedEventJson(), 24);
        givenGeneratedCorrelationId();
        doThrow(new IncompleteHearingDetailsException(HEARING_ID))
                .when(ingestionService).ingestAndPersistOnce(HEARING_ID, HEARING_DAY);

        consumer.processMessage(context);

        verify(context, never()).complete();
        verify(context).deadLetter(deadLetterCaptor.capture());
        assertThat(deadLetterCaptor.getValue().getDeadLetterReason())
                .isEqualTo("IncompleteHearingDetailsException after 24 attempts (deliveryCount:1)");
        verify(clientFactory, never()).senderClient();
    }

    @Test
    void processMessage_should_deadLetter_whenIncompleteAndNativeDeliveryLimitReached_evenIfAppAttemptsRemain() {
        when(properties.getMaxTries()).thenReturn(24);
        givenMessage(hearingResultedEventJson(), 1, MAX_DELIVERY_COUNT);
        givenGeneratedCorrelationId();
        doThrow(new IncompleteHearingDetailsException(HEARING_ID))
                .when(ingestionService).ingestAndPersistOnce(HEARING_ID, HEARING_DAY);

        consumer.processMessage(context);

        verify(context, never()).complete();
        verify(context).deadLetter(deadLetterCaptor.capture());
        assertThat(deadLetterCaptor.getValue().getDeadLetterReason())
                .isEqualTo("IncompleteHearingDetailsException after 1 attempts (deliveryCount:10)");
        verify(clientFactory, never()).senderClient();
    }

    @Test
    void processMessage_should_deadLetter_whenUnexpectedExceptionAndNativeDeliveryLimitReached() {
        when(properties.getMaxTries()).thenReturn(24);
        givenMessage(hearingResultedEventJson(), null, MAX_DELIVERY_COUNT);
        givenGeneratedCorrelationId();
        doThrow(new IllegalStateException("malformed cache payload"))
                .when(ingestionService).ingestAndPersistOnce(HEARING_ID, HEARING_DAY);

        consumer.processMessage(context);

        verify(context, never()).abandon();
        verify(context, never()).complete();
        verify(context).deadLetter(deadLetterCaptor.capture());
        assertThat(deadLetterCaptor.getValue().getDeadLetterReason())
                .isEqualTo("IllegalStateException after 1 attempts (deliveryCount:10)");
        verify(clientFactory, never()).senderClient();
    }

    @Test
    void processMessage_should_deadLetter_whenUnexpectedExceptionAndAttemptsExhausted() {
        when(properties.getMaxTries()).thenReturn(24);
        givenMessage(hearingResultedEventJson(), 24);
        givenGeneratedCorrelationId();
        doThrow(new IllegalStateException("malformed cache payload"))
                .when(ingestionService).ingestAndPersistOnce(HEARING_ID, HEARING_DAY);

        consumer.processMessage(context);

        verify(context, never()).complete();
        verify(context).deadLetter(deadLetterCaptor.capture());
        assertThat(deadLetterCaptor.getValue().getDeadLetterReason())
                .isEqualTo("IllegalStateException after 24 attempts (deliveryCount:1)");
        verify(clientFactory, never()).senderClient();
    }

    @Test
    void processError_should_notThrow() {
        final com.azure.messaging.servicebus.ServiceBusErrorContext errorContext =
                org.mockito.Mockito.mock(com.azure.messaging.servicebus.ServiceBusErrorContext.class);
        when(errorContext.getException()).thenReturn(new RuntimeException("amqp link closed"));

        consumer.processError(errorContext);
    }

    private void givenMessage(final String body, final Integer attempt) {
        givenMessage(body, attempt, 1L);
    }

    private void givenMessage(final String body, final Integer attempt, final long deliveryCount) {
        when(context.getMessage()).thenReturn(message);
        when(message.getBody()).thenReturn(BinaryData.fromString(body));
        when(message.getApplicationProperties())
                .thenReturn(attempt == null ? Map.of() : Map.of("attempt", attempt));
        when(message.getDeliveryCount()).thenReturn(deliveryCount);
    }

    private void givenFollowUpAfterIncompleteHearing() {
        doThrow(new IncompleteHearingDetailsException(HEARING_ID))
                .when(ingestionService).ingestAndPersistOnce(HEARING_ID, HEARING_DAY);
        when(retryService.getNextTryTime(1)).thenReturn(OffsetDateTime.parse("2026-07-28T10:00:02Z"));
        when(clientFactory.senderClient()).thenReturn(senderClient);
    }

    private void givenGeneratedCorrelationId() {
        when(uuidService.randomString()).thenReturn(GENERATED_CORRELATION_ID);
    }

    private String hearingResultedEventJson() {
        final HearingResultedEvent event = new HearingResultedEvent()
                .id("evt-1")
                .eventType("Hearing_Resulted")
                .data(new HearingResultedEventData()
                        .hearingId(HEARING_ID)
                        .hearingDay(HEARING_DAY)
                        .userId(USER_ID));
        return objectMapper.writeValueAsString(event);
    }

    private String unrecognizedEventTypeJson() {
        final HearingResultedEvent event = new HearingResultedEvent().id("evt-1").eventType("Some_Other_Event");
        return objectMapper.writeValueAsString(event);
    }
}
