package dev.georgi.portfolio.order;

import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;

@Configuration
class KafkaTopicConfiguration {

    @Bean
    NewTopic orderStatusChangedTopic() {
        return TopicBuilder.name(OrderApplicationService.TOPIC)
                .partitions(1)
                .replicas(1)
                .build();
    }
}
