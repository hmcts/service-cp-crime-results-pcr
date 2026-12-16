package uk.gov.hmcts.cp.servicebus.services;

import com.azure.core.util.BinaryData;
import com.azure.messaging.servicebus.ServiceBusErrorContext;
import com.azure.messaging.servicebus.ServiceBusMessage;
import com.azure.messaging.servicebus.ServiceBusProcessorClient;
import com.azure.messaging.servicebus.ServiceBusReceivedMessage;
import com.azure.messaging.servicebus.ServiceBusReceivedMessageContext;
import com.azure.messaging.servicebus.ServiceBusSenderClient;
import com.azure.messaging.servicebus.models.DeadLetterOptions;
import jakarta.annotation.PostConstruct;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.awaitility.core.ConditionTimeoutException;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import uk.gov.hmcts.cp.filters.tracing.CorrelationId;
import uk.gov.hmcts.cp.filters.tracing.TracingFilter;
import uk.gov.hmcts.cp.filters.tracing.UUIDService;
import uk.gov.hmcts.cp.openapi.model.HearingResultedEvent;
import uk.gov.hmcts.cp.openapi.model.HearingResultedEventData;
import uk.gov.hmcts.cp.servicebus.config.ServiceBusProperties;
import uk.gov.hmcts.cp.services.ingestion.ResultsIngestionService;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import static org.awaitility.Awaitility.await;

@Slf4j
@Service
@RequiredArgsConstructor
public class HearingResultedServiceBusConsumer {

    private static final String HEARING_RESULTED_EVENT_TYPE = "Hearing_Resulted";
    private static final String ATTEMPT_PROPERTY = "attempt";
    private static final String MALFORMED_PAYLOAD_REASON = "Malformed HearingResultedEvent payload";
    private static final Duration MAX_READINESS_WAIT = Duration.ofMinutes(2);
    private static final Duration READINESS_POLL_INTERVAL = Duration.ofSeconds(2);
    private static final Duration FOLLOW_UP_TIME_TO_LIVE = Duration.ofHours(24);
    // The Service Bus emulator's admin API can report itself connectable (isServiceBusReady)
    // slightly before it finishes loading the queues declared in its mounted Config.json, so a
    // single immediate queueExists check can lose that race in CI even though the queue is
    // genuinely provisioned — poll briefly rather than failing on the first miss.
    private static final Duration QUEUE_PROVISIONING_WAIT = Duration.ofSeconds(15);
    private static final Duration QUEUE_PROVISIONING_POLL_INTERVAL = Duration.ofSeconds(1);

    private final ServiceBusProvisioningService provisioningService;
    private final ServiceBusClientFactory clientFactory;
    private final ServiceBusProperties properties;
    private final ResultsIngestionService ingestionService;
    private final ObjectMapper objectMapper;
    private final ServiceBusRetryService retryService;
    private final UUIDService uuidService;

    private ServiceBusProcessorClient processorClient;
    private int maxDeliveryCount;

    @PostConstruct
    public void initialise() {
        if (!properties.isAutoStartProcessors()) {
            log.info("service-bus.auto-start-processors=false — skipping Service Bus initialisation");
            return;
        }
        awaitServiceBusReady();
        ensureQueueProvisioned();
        maxDeliveryCount = provisioningService.maxDeliveryCountOf(ServiceBusProperties.QUEUE_NAME);
        processorClient = clientFactory.processorClientBuilder()
                .processMessage(this::processMessage)
                .processError(this::processError)
                .buildProcessorClient();
        processorClient.start();
        log.info("HearingResultedServiceBusConsumer started on pcr queue:{} maxDeliveryCount:{}",
                ServiceBusProperties.QUEUE_NAME, maxDeliveryCount);
    }

    private void awaitServiceBusReady() {
        await().atMost(MAX_READINESS_WAIT)
                .pollInterval(READINESS_POLL_INTERVAL)
                .until(provisioningService::isServiceBusReady);
    }

    private void ensureQueueProvisioned() {
        try {
            await().atMost(QUEUE_PROVISIONING_WAIT)
                    .pollInterval(QUEUE_PROVISIONING_POLL_INTERVAL)
                    .until(() -> provisioningService.queueExists(ServiceBusProperties.QUEUE_NAME));
        } catch (ConditionTimeoutException e) {
            log.error("ensureQueueProvisioned queue {} does not exist — expected to be provisioned by Terraform",
                    ServiceBusProperties.QUEUE_NAME);
            throw new IllegalStateException("Queue " + ServiceBusProperties.QUEUE_NAME
                    + " does not exist — expected to be provisioned by Terraform");
        }
    }

    /* default */ void processMessage(final ServiceBusReceivedMessageContext context) {
        final ServiceBusReceivedMessage message = context.getMessage();
        final int attempt = attemptOf(message);
        MDC.put(TracingFilter.CORRELATION_ID_KEY, correlationIdOf(message));
        try {
            handle(context, message, attempt);
        } catch (Exception e) {
            handleFailure(context, message, attempt, e);
        } finally {
            MDC.remove(TracingFilter.CORRELATION_ID_KEY);
        }
    }

    // Every failure gets the same scheduled-backoff retry via scheduleFollowUp, up to maxTries.
    // Native ASB dead-lettering is only the terminal fallback once that's exhausted.
    private void handleFailure(final ServiceBusReceivedMessageContext context, final ServiceBusReceivedMessage message,
                                final int attempt, final Exception e) {
        if (attempt >= properties.getMaxTries() || nativeDeliveryLimitReached(message)) {
            log.error("processMessage exhausted after {} attempts deliveryCount:{} — dead-lettering. {}",
                    attempt, message.getDeliveryCount(), e.getMessage(), e);
            context.deadLetter(new DeadLetterOptions()
                    .setDeadLetterReason(e.getClass().getSimpleName() + " after " + attempt
                            + " attempts (deliveryCount:" + message.getDeliveryCount() + ")"));
            return;
        }
        log.error("processMessage failed on attempt {} deliveryCount:{} — scheduling retry. {}",
                attempt, message.getDeliveryCount(), e.getMessage(), e);
        context.complete();
        scheduleFollowUp(message, attempt);
    }

    private boolean nativeDeliveryLimitReached(final ServiceBusReceivedMessage message) {
        return message.getDeliveryCount() >= maxDeliveryCount;
    }

    private String correlationIdOf(final ServiceBusReceivedMessage message) {
        String correlationId = message.getCorrelationId();
        if (!CorrelationId.isValid(correlationId)) {
            correlationId = commonPlatformCorrelationId(message);
        }
        if (!CorrelationId.isValid(correlationId)) {
            correlationId = uuidService.randomString();
            log.info("No usable correlation ID on the message. Generated correlationId:{}", correlationId);
        }
        return correlationId;
    }

    private String commonPlatformCorrelationId(final ServiceBusReceivedMessage message) {
        return message.getApplicationProperties().entrySet().stream()
                .filter(entry -> CorrelationId.COMMON_PLATFORM_CORRELATION_ID.equalsIgnoreCase(entry.getKey()))
                .map(Map.Entry::getValue)
                .filter(Objects::nonNull)
                .map(Object::toString)
                .findFirst()
                .orElse(null);
    }

    private void handle(final ServiceBusReceivedMessageContext context, final ServiceBusReceivedMessage message,
                         final int attempt) {
        final Optional<HearingResultedEvent> event = deserialize(context, message, attempt);
        if (event.isEmpty()) {
            return;
        }
        processEvent(event.get(), context, message, attempt);
    }

    private Optional<HearingResultedEvent> deserialize(final ServiceBusReceivedMessageContext context,
                                                         final ServiceBusReceivedMessage message, final int attempt) {
        HearingResultedEvent event = null;
        try {
            event = objectMapper.readValue(message.getBody().toString(), HearingResultedEvent.class);
        } catch (JacksonException e) {
            log.error("handle malformed message body on attempt {} — dead-lettering, not redelivering. {}",
                    attempt, e.getMessage());
            context.deadLetter(new DeadLetterOptions().setDeadLetterReason(MALFORMED_PAYLOAD_REASON));
        }
        return Optional.ofNullable(event);
    }

    private void processEvent(final HearingResultedEvent event, final ServiceBusReceivedMessageContext context,
                               final ServiceBusReceivedMessage message, final int attempt) {
        final HearingResultedEventData data = event.getData();
        log.info("HearingResultedServiceBusConsumer received channel:servicebus attempt:{} deliveryCount:{} "
                        + "hearingId:{} hearingDay:{} userId:{}",
                attempt, message.getDeliveryCount(), data.getHearingId(), data.getHearingDay(), data.getUserId());
        if (!HEARING_RESULTED_EVENT_TYPE.equals(event.getEventType())) {
            throw new IllegalArgumentException("Unrecognized eventType: " + event.getEventType());
        }
        ingestionService.ingestAndPersistOnce(data.getHearingId(), data.getHearingDay());
        context.complete();
    }

    private void scheduleFollowUp(final ServiceBusReceivedMessage message, final int attempt) {
        final ServiceBusMessage followUp = new ServiceBusMessage(BinaryData.fromBytes(message.getBody().toBytes()));
        followUp.getApplicationProperties().put(ATTEMPT_PROPERTY, attempt + 1);
        followUp.setCorrelationId(MDC.get(TracingFilter.CORRELATION_ID_KEY));
        followUp.setTimeToLive(FOLLOW_UP_TIME_TO_LIVE);
        final OffsetDateTime nextTryTime = retryService.getNextTryTime(attempt);
        followUp.setScheduledEnqueueTime(nextTryTime);
        try (ServiceBusSenderClient sender = clientFactory.senderClient()) {
            sender.sendMessage(followUp);
        }
        log.info("scheduleFollowUp sent attempt:{} nextTryTime:{}", attempt + 1, nextTryTime);
    }

    private int attemptOf(final ServiceBusReceivedMessage message) {
        final Object value = message.getApplicationProperties().get(ATTEMPT_PROPERTY);
        return value == null ? 1 : (Integer) value;
    }

    /* default */ void processError(final ServiceBusErrorContext errorContext) {
        log.error("processError unexpected error on pcr queue:{}", ServiceBusProperties.QUEUE_NAME, errorContext.getException());
    }
}
