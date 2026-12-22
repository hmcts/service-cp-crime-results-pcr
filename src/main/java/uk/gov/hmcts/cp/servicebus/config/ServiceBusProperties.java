package uk.gov.hmcts.cp.servicebus.config;

import lombok.Getter;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Slf4j
@Service
@Getter
public class ServiceBusProperties {

    private static final String HTTPS = "https";

    // Fixed, not environment config — Terraform provisions this queue with an identical name everywhere.
    public static final String QUEUE_NAME = "pcr.hearing-resulted";

    private final String connectionString;
    private final boolean autoStartProcessors;
    private final int maxTries;
    private final int maxDeliveryCount;

    public ServiceBusProperties(
            @Value("${service-bus.connection}") final String connectionString,
            @Value("${service-bus.auto-start-processors}") final boolean autoStartProcessors,
            @Value("${service-bus.max-tries}") final int maxTries,
            @Value("${service-bus.max-delivery-count}") final int maxDeliveryCount
    ) {
        log.info("ServiceBusProperties initialised queueName:{} autoStartProcessors:{} maxTries:{} maxDeliveryCount:{}",
                QUEUE_NAME, autoStartProcessors, maxTries, maxDeliveryCount);
        this.connectionString = connectionString;
        this.autoStartProcessors = autoStartProcessors;
        this.maxTries = maxTries;
        this.maxDeliveryCount = maxDeliveryCount;
    }

    public boolean isEmulator() {
        return !connectionString.contains(HTTPS);
    }
}
