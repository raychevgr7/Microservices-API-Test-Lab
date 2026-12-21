package dev.georgi.portfolio.notification;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.util.LinkedHashMap;
import java.util.Map;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.boot.autoconfigure.kafka.KafkaProperties;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.DelegatingByTypeSerializer;
import org.springframework.kafka.support.serializer.JsonSerializer;
import org.springframework.util.backoff.FixedBackOff;

@Configuration
class KafkaErrorConfiguration {
    @Bean
    NewTopic orderEventsDeadLetterTopic() {
        return TopicBuilder.name("order-status-changed.DLT").partitions(1).replicas(1).build();
    }

    @Bean
    DefaultErrorHandler kafkaErrorHandler(KafkaProperties properties) {
        var serializers = new LinkedHashMap<Class<?>, org.apache.kafka.common.serialization.Serializer<?>>();
        serializers.put(byte[].class, new ByteArraySerializer());
        serializers.put(Object.class, new JsonSerializer<>());
        var factory = new DefaultKafkaProducerFactory<String, Object>(properties.buildProducerProperties(null),
                new StringSerializer(), new DelegatingByTypeSerializer(serializers, true));
        var template = new KafkaTemplate<>(factory);
        var recoverer = new DeadLetterPublishingRecoverer(template,
                (record, exception) -> deadLetterPartition(record));
        recoverer.setFailIfSendResultIsError(true);
        var handler = new DefaultErrorHandler(recoverer, new FixedBackOff(5000L, 3L));
        handler.setClassifications(Map.of(org.springframework.kafka.support.serializer.DeserializationException.class, false), true);
        return handler;
    }

    static TopicPartition deadLetterPartition(ConsumerRecord<?, ?> record) {
        return new TopicPartition(record.topic() + ".DLT", -1);
    }
}
