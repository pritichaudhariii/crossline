package dev.crossline;

import java.util.List;
import java.util.Map;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.localstack.LocalStackContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/**
 * The whole service on a real port, with PostgreSQL and LocalStack in containers. The containers are
 * started once and shared by every test class. The feed is off; tests hand trades to the sink.
 */
@SpringBootTest(webEnvironment = WebEnvironment.RANDOM_PORT)
public abstract class IntegrationTest {
    protected static final PostgreSQLContainer POSTGRES = new PostgreSQLContainer("postgres:17-alpine");
    protected static final LocalStackContainer LOCALSTACK =
            new LocalStackContainer("localstack/localstack:4.14.0").withServices("sns", "sqs");
    protected static final SnsClient SNS;
    protected static final SqsClient SQS;
    private static final String TOPIC;

    static {
        POSTGRES.start();
        LOCALSTACK.start();
        // The service finds these through the SDK's default credential chain.
        System.setProperty("aws.accessKeyId", "test");
        System.setProperty("aws.secretAccessKey", "test");
        var credentials = StaticCredentialsProvider.create(AwsBasicCredentials.create("test", "test"));
        SNS = SnsClient.builder().endpointOverride(LOCALSTACK.getEndpoint()).region(Region.US_EAST_1)
                .credentialsProvider(credentials).build();
        SQS = SqsClient.builder().endpointOverride(LOCALSTACK.getEndpoint()).region(Region.US_EAST_1)
                .credentialsProvider(credentials).build();
        TOPIC = SNS.createTopic(b -> b.name("crossline-alerts")).topicArn();
        for (String queue : List.of("crossline-push", "crossline-history")) {
            String url = SQS.createQueue(b -> b.queueName(queue)).queueUrl();
            String arn = SQS.getQueueAttributes(b -> b.queueUrl(url).attributeNames(QueueAttributeName.QUEUE_ARN))
                    .attributes().get(QueueAttributeName.QUEUE_ARN);
            SNS.subscribe(b -> b.topicArn(TOPIC).protocol("sqs").endpoint(arn)
                    .attributes(Map.of("RawMessageDelivery", "true")));
        }
    }

    @DynamicPropertySource
    static void connect(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", POSTGRES::getUsername);
        registry.add("spring.datasource.password", POSTGRES::getPassword);
        registry.add("crossline.jwt-secret", () -> "only-for-tests-only-for-tests-only-for-tests");
        registry.add("crossline.feed.mode", () -> "none");
        registry.add("crossline.messaging.endpoint", () -> LOCALSTACK.getEndpoint().toString());
        registry.add("crossline.messaging.topic-arn", () -> TOPIC);
    }
}
