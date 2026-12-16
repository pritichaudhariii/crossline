package dev.crossline.messaging;

import dev.crossline.CrosslineProperties;
import java.net.URI;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.awscore.client.builder.AwsClientBuilder;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;

/** Credentials come from the SDK's default chain: the instance role on EC2, environment variables elsewhere. */
@Configuration
class AwsConfig {

    @Bean
    SnsClient sns(CrosslineProperties properties) {
        return at(properties, SnsClient.builder()).build();
    }

    @Bean
    SqsClient sqs(CrosslineProperties properties) {
        return at(properties, SqsClient.builder()).build();
    }

    private static <B extends AwsClientBuilder<B, ?>> B at(CrosslineProperties properties, B builder) {
        builder.region(Region.of(properties.messaging().region()));
        String endpoint = properties.messaging().endpoint();
        if (endpoint != null && !endpoint.isBlank()) builder.endpointOverride(URI.create(endpoint));
        return builder;
    }
}
