package com.salus.healthytable.service;

import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Properties;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 인증 메일은 요청 스레드가 아니라 메일 스레드에서 보내고, 발송 실패가 호출한 쪽으로 전해지지 않는지 확인합니다
 * (등록된 이메일만 SMTP를 기다리거나 503이 나면 가입 여부가 드러나기 때문).
 */
class AuthMailServiceTest {

    @Test
    @SuppressWarnings("unchecked")
    void mailIsSentOffRequestThreadAndFailuresDoNotPropagate() throws Exception {
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenReturn(new MimeMessage(Session.getInstance(new Properties())));
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(sender);
        CountDownLatch sent = new CountDownLatch(1);
        String[] threadName = new String[1];
        doAnswer(invocation -> {
            threadName[0] = Thread.currentThread().getName();
            sent.countDown();
            throw new MailSendException("smtp down");
        }).when(sender).send(any(MimeMessage.class));
        AuthMailService service = new AuthMailService(provider, "no-reply@salus.test", "smtp.example.test");

        service.sendPasswordResetCode("user@example.test", "123456");

        assertThat(sent.await(5, TimeUnit.SECONDS)).isTrue();
        assertThat(threadName[0]).isEqualTo("auth-mail").isNotEqualTo(Thread.currentThread().getName());
        service.shutdown();
    }

    @ParameterizedTest
    @CsvSource({
            "SIGNUP, 이메일 인증 코드, 가입 화면에 아래 코드를 10분 안에 입력해 주세요.",
            "RESET, 비밀번호 재설정 코드, 비밀번호는 바뀌지 않았습니다.",
            "REGISTERED, 이미 가입된 이메일입니다, 기존에 쓰던 방법으로 로그인해 주세요.",
            "SOCIAL_ONLY, 비밀번호 재설정 안내, 가입할 때 사용한 소셜 로그인으로 접속해 주세요."
    })
    @SuppressWarnings("unchecked")
    void mailHasBrandAndReadableHtmlAndPlainText(String kind, String title, String expectedCopy) throws Exception {
        Session session = Session.getInstance(new Properties());
        JavaMailSender sender = mock(JavaMailSender.class);
        when(sender.createMimeMessage()).thenReturn(new MimeMessage(session));
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(sender);
        CompletableFuture<MimeMessage> sent = new CompletableFuture<>();
        doAnswer(invocation -> {
            sent.complete(invocation.getArgument(0));
            return null;
        }).when(sender).send(any(MimeMessage.class));
        AuthMailService service = new AuthMailService(provider, "no-reply@salus.test", "smtp.example.test");

        String recipient = "user@example.test";
        String code = "012345";
        ByteArrayOutputStream wire = new ByteArrayOutputStream();
        try {
            switch (kind) {
                case "SIGNUP" -> service.sendSignupCode(recipient, code);
                case "RESET" -> service.sendPasswordResetCode(recipient, code);
                case "REGISTERED" -> service.sendAlreadyRegistered(recipient);
                case "SOCIAL_ONLY" -> service.sendSocialOnlyNotice(recipient);
                default -> throw new IllegalArgumentException(kind);
            }
            sent.get(5, TimeUnit.SECONDS).writeTo(wire);
        } finally {
            service.shutdown();
        }
        MimeMessage message = new MimeMessage(session, new ByteArrayInputStream(wire.toByteArray()));
        InternetAddress from = (InternetAddress) message.getFrom()[0];
        assertThat(from.getAddress()).isEqualTo("no-reply@salus.test");
        assertThat(from.getPersonal()).isEqualTo("SALUS");
        assertThat(message.getRecipients(Message.RecipientType.TO)).containsExactly(new InternetAddress(recipient));
        assertThat(message.getSubject()).isEqualTo("[Salus] " + title);
        assertThat(message.isMimeType("multipart/alternative")).isTrue();
        MimeMultipart content = (MimeMultipart) message.getContent();
        assertThat(content.getCount()).isEqualTo(2);
        assertThat(content.getBodyPart(0).isMimeType("text/plain")).isTrue();
        assertThat(content.getBodyPart(1).isMimeType("text/html")).isTrue();
        String plain = (String) content.getBodyPart(0).getContent();
        String html = (String) content.getBodyPart(1).getContent();
        assertThat(plain).contains(title, expectedCopy, "직접 요청하지 않았다면");
        assertThat(html).contains("lang=\"ko\"", "SALUS", title, expectedCopy, "직접 요청하지 않았다면");
        if (kind.equals("SIGNUP") || kind.equals("RESET")) {
            assertThat(plain).contains(code, "10분");
            assertThat(html).contains(">" + code + "</p>", "10분");
        } else {
            assertThat(plain).doesNotContain("인증 코드:");
            assertThat(html).doesNotContain("letter-spacing:4px");
        }
    }

    @Test
    @SuppressWarnings("unchecked")
    void unavailableWithoutHostOrFrom() {
        ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(mock(JavaMailSender.class));

        assertThat(new AuthMailService(provider, "", "smtp.example.test").available()).isFalse();
        assertThat(new AuthMailService(provider, "no-reply@salus.test", "").available()).isFalse();
        assertThat(new AuthMailService(provider, "no-reply@salus.test", "smtp.example.test").available()).isTrue();
    }
}
