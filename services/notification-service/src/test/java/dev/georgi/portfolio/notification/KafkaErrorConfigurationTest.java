package dev.georgi.portfolio.notification;

import static org.junit.jupiter.api.Assertions.assertEquals;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;

class KafkaErrorConfigurationTest {
    @Test
    void deadLetterPartitionIsChosenByBrokerEvenForHigherSourcePartitions() {
        var source = new ConsumerRecord<>("order-status-changed", 5, 42L, "key", "bad payload");
        var destination = KafkaErrorConfiguration.deadLetterPartition(source);
        assertEquals("order-status-changed.DLT", destination.topic());
        assertEquals(-1, destination.partition());
    }
}
