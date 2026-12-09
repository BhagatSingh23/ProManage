package com.promanage.support;

import com.promanage.common.mail.EmailSender;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.mail.MailSendException;

public class CapturingEmailSender implements EmailSender {

    public record SentEmail(String to, String subject, String body) {}

    private static final Pattern TOKEN_LINE = Pattern.compile("(?m)^([A-Za-z0-9_-]{20,})$");

    private final List<SentEmail> sent = new CopyOnWriteArrayList<>();
    private final AtomicInteger remainingFailures = new AtomicInteger(0);

    @Override
    public void send(String to, String subject, String body) {
        if (remainingFailures.get() > 0 && remainingFailures.getAndDecrement() > 0) {
            throw new MailSendException("Simulated SMTP outage");
        }
        sent.add(new SentEmail(to, subject, body));
    }

    public void failNext(int count) {
        remainingFailures.set(count);
    }

    public void clearFailures() {
        remainingFailures.set(0);
    }

    public List<SentEmail> getSent() {
        return List.copyOf(sent);
    }

    public void clear() {
        sent.clear();
        remainingFailures.set(0);
    }

    public Optional<String> latestTokenFor(String email) {
        for (int i = sent.size() - 1; i >= 0; i--) {
            SentEmail item = sent.get(i);
            if (item.to().equalsIgnoreCase(email)) {
                Matcher matcher = TOKEN_LINE.matcher(item.body());
                if (matcher.find()) {
                    return Optional.of(matcher.group(1));
                }
            }
        }
        return Optional.empty();
    }
}
