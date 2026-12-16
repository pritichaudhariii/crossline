package dev.crossline.notifier;

import java.util.Map;
import software.amazon.awssdk.services.ses.SesClient;
import software.amazon.awssdk.services.sns.SnsClient;
import software.amazon.awssdk.services.sns.model.MessageAttributeValue;

final class AwsSender implements Sender {
    private final SesClient ses;
    private final SnsClient sns;
    private final String from;

    AwsSender(SesClient ses, SnsClient sns, String from) {
        this.ses = ses;
        this.sns = sns;
        this.from = from;
    }

    @Override
    public void email(String to, String subject, String body) {
        ses.sendEmail(b -> b.source(from).destination(d -> d.toAddresses(to))
                .message(m -> m.subject(s -> s.data(subject).charset("UTF-8"))
                        .body(x -> x.text(t -> t.data(body).charset("UTF-8")))));
    }

    @Override
    public void text(String phone, String body) {
        // Transactional: the carrier routes it for delivery and not for price.
        sns.publish(b -> b.phoneNumber(phone).message(body).messageAttributes(Map.of("AWS.SNS.SMS.SMSType",
                MessageAttributeValue.builder().dataType("String").stringValue("Transactional").build())));
    }
}
