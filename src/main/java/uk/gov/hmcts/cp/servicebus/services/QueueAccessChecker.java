package uk.gov.hmcts.cp.servicebus.services;

import com.azure.messaging.servicebus.ServiceBusReceiverClient;
import com.azure.messaging.servicebus.ServiceBusSenderClient;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import uk.gov.hmcts.cp.servicebus.config.ServiceBusProperties;

@Service
@Slf4j
@RequiredArgsConstructor
public class QueueAccessChecker {

    private final ServiceBusClientFactory clientFactory;

    public boolean canReceive() {
        boolean accessible;
        try (ServiceBusReceiverClient receiver = clientFactory.accessCheckReceiverClient()) {
            receiver.peekMessage();
            log.info("Service Bus queue {} can be read", ServiceBusProperties.QUEUE_NAME);
            accessible = true;
        } catch (Exception e) {
            log.warn("Service Bus queue {} cannot be read. {}", ServiceBusProperties.QUEUE_NAME, e.getMessage());
            accessible = false;
        }
        return accessible;
    }

    public boolean canSend() {
        boolean accessible;
        try (ServiceBusSenderClient sender = clientFactory.accessCheckSenderClient()) {
            sender.createMessageBatch();
            log.info("Service Bus queue {} can be sent to", ServiceBusProperties.QUEUE_NAME);
            accessible = true;
        } catch (Exception e) {
            log.warn("Service Bus queue {} cannot be sent to. {}", ServiceBusProperties.QUEUE_NAME, e.getMessage());
            accessible = false;
        }
        return accessible;
    }
}
