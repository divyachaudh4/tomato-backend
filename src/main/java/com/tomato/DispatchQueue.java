package com.tomato;

import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;

@Component
class DispatchQueue {
    static final String TOPIC = "order.ready";

    private final KafkaTemplate<String, String> kafka;

    DispatchQueue(KafkaTemplate<String, String> kafka) {
        this.kafka = kafka;
    }

    @Bean
    static NewTopic orderReadyTopic() {
        return TopicBuilder.name(TOPIC).partitions(3).replicas(1).build();
    }

    /** Called after the database commit. If it is lost, the scheduler publishes the order again. */
    void publish(UUID orderId) {
        try {
            kafka.send(TOPIC, orderId.toString(), orderId.toString());
        } catch (Exception e) {
            LoggerFactory.getLogger(DispatchQueue.class).warn("publish failed for {}", orderId, e);
        }
    }
}
