package com.rebac.gateway.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.DirectExchange;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ configuration for async document ingestion.
 *
 * <p>Spring Boot (producer) publishes ingestion requests to the
 * {@code ingestion.documents} queue. Python rag-engine workers (consumers)
 * process them asynchronously.
 *
 * <p>Includes a dead-letter queue for failed messages (retry 3 times, then DLQ).
 */
@Configuration
public class RabbitConfig {

    public static final String INGESTION_EXCHANGE = "ingestion.exchange";
    public static final String INGESTION_QUEUE = "ingestion.documents";
    public static final String INGESTION_ROUTING_KEY = "ingestion.documents";
    public static final String INGESTION_DLQ = "ingestion.documents.dlq";

    @Bean
    public DirectExchange ingestionExchange() {
        return new DirectExchange(INGESTION_EXCHANGE);
    }

    @Bean
    public Queue ingestionQueue() {
        return QueueBuilder.durable(INGESTION_QUEUE)
                .withArgument("x-dead-letter-exchange", "")
                .withArgument("x-dead-letter-routing-key", INGESTION_DLQ)
                .withArgument("x-message-ttl", 86400000) // 24h TTL
                .build();
    }

    @Bean
    public Queue ingestionDeadLetterQueue() {
        return QueueBuilder.durable(INGESTION_DLQ).build();
    }

    @Bean
    public Binding ingestionBinding(Queue ingestionQueue, DirectExchange ingestionExchange) {
        return BindingBuilder.bind(ingestionQueue)
                .to(ingestionExchange)
                .with(INGESTION_ROUTING_KEY);
    }

    @Bean
    public MessageConverter jsonMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory,
                                        MessageConverter jsonMessageConverter) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMessageConverter(jsonMessageConverter);
        return template;
    }
}
