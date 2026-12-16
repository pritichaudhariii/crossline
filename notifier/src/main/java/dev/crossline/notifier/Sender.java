package dev.crossline.notifier;

interface Sender {
    void email(String to, String subject, String body);

    void text(String phone, String body);
}
