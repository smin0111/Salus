package com.salus.healthytable.service;

import jakarta.annotation.PreDestroy;
import jakarta.mail.MessagingException;
import jakarta.mail.internet.MimeBodyPart;
import jakarta.mail.internet.MimeMessage;
import jakarta.mail.internet.MimeMultipart;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.web.util.HtmlUtils;

import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/**
 * 이메일 로그인용 메일(가입 인증 코드, 비밀번호 재설정 코드, 안내)을 SMTP로 보냅니다.
 * spring.mail.host와 app.mail.from이 없으면 보내지 않고 available()=false입니다(가짜로 성공하지 않음).
 * 보내기는 요청 스레드가 아니라 전용 스레드 하나에서 합니다(대기 100통, 넘치면 버리고 로그). SMTP를 기다리는 시간이나
 * 발송 실패가 응답에 드러나면 가입 여부를 알 수 있기 때문입니다. 메일 본문·받는 주소는 로그에 남기지 않습니다.
 */
@Service
@Slf4j
public class AuthMailService {

    private static final String SENDER_NAME = "SALUS";
    private static final String IGNORE_NOTICE = "직접 요청하지 않았다면 이 메일을 무시해 주세요.";
    private static final String UTF_8 = StandardCharsets.UTF_8.name();

    private final ObjectProvider<JavaMailSender> mailSender;
    private final String from;
    private final String host;
    private final ExecutorService executor = new ThreadPoolExecutor(1, 1, 0, TimeUnit.MILLISECONDS,
            new ArrayBlockingQueue<>(100), runnable -> {
                Thread thread = new Thread(runnable, "auth-mail");
                thread.setDaemon(true);
                return thread;
            }, (runnable, pool) -> log.warn("Auth mail dropped. reason=queue_full"));

    public AuthMailService(ObjectProvider<JavaMailSender> mailSender, @Value("${app.mail.from:}") String from,
            @Value("${spring.mail.host:}") String host) {
        this.mailSender = mailSender;
        this.from = from == null ? "" : from.trim();
        this.host = host == null ? "" : host.trim();
    }

    public boolean available() {
        return !from.isEmpty() && !host.isEmpty() && mailSender.getIfAvailable() != null;
    }

    @PreDestroy
    void shutdown() {
        executor.shutdown();
    }

    public void sendSignupCode(String to, String code) {
        sendLater(to, "이메일 인증 코드", "가입 화면에 아래 코드를 10분 안에 입력해 주세요.", code, IGNORE_NOTICE);
    }

    public void sendPasswordResetCode(String to, String code) {
        sendLater(to, "비밀번호 재설정 코드", "비밀번호 찾기 화면에 아래 코드를 10분 안에 입력해 주세요.", code,
                IGNORE_NOTICE + " 비밀번호는 바뀌지 않았습니다.");
    }

    // 이미 가입된 이메일로 가입 코드를 요청했을 때: 가입 여부를 화면에 드러내지 않고 메일로만 알립니다.
    public void sendAlreadyRegistered(String to) {
        sendLater(to, "이미 가입된 이메일입니다",
                "이 이메일로 이미 Salus 계정이 있어요. 기존에 쓰던 방법으로 로그인해 주세요.\n"
                        + "이메일로 가입했고 비밀번호가 기억나지 않으면 로그인 화면의 ‘비밀번호 찾기’를 이용해 주세요.",
                null, IGNORE_NOTICE);
    }

    // 소셜 로그인으로만 가입한 이메일로 비밀번호 재설정을 요청했을 때
    public void sendSocialOnlyNotice(String to) {
        sendLater(to, "비밀번호 재설정 안내",
                "이 계정은 소셜 로그인으로 가입되어 Salus 비밀번호가 없어요. 가입할 때 사용한 소셜 로그인으로 접속해 주세요.",
                null, IGNORE_NOTICE);
    }

    private void sendLater(String to, String title, String body, String code, String notice) {
        executor.execute(() -> {
            try {
                send(to, title, body, code, notice);
            } catch (MailUnavailableException e) {
                // 원인은 send에서 로그로 남겼습니다. 화면에는 이미 같은 "보냈어요"를 응답했습니다.
            } catch (RuntimeException e) {
                log.warn("Auth mail send failed. type={}", e.getClass().getSimpleName());
            }
        });
    }

    private void send(String to, String title, String body, String code, String notice) {
        JavaMailSender sender = mailSender.getIfAvailable();
        if (sender == null || !available()) {
            throw new MailUnavailableException();
        }
        try {
            MimeMessage message = sender.createMimeMessage();
            MimeMessageHelper headers = new MimeMessageHelper(message, UTF_8);
            headers.setFrom(from, SENDER_NAME);
            headers.setTo(to);
            headers.setSubject("[Salus] " + title);

            MimeBodyPart plainPart = new MimeBodyPart();
            String plainCode = code == null ? "" : "\n\n인증 코드: " + code;
            plainPart.setText(title + "\n\n" + body + plainCode + "\n\n" + notice, UTF_8);
            MimeBodyPart htmlPart = new MimeBodyPart();
            htmlPart.setText(renderHtml(title, body, code, notice), UTF_8, "html");
            MimeMultipart alternatives = new MimeMultipart("alternative");
            alternatives.addBodyPart(plainPart);
            alternatives.addBodyPart(htmlPart);
            message.setContent(alternatives);
            sender.send(message);
        } catch (MailException | MessagingException | UnsupportedEncodingException e) {
            log.warn("Auth mail send failed. type={}", e.getClass().getSimpleName());
            throw new MailUnavailableException();
        }
    }

    private static String renderHtml(String title, String body, String code, String notice) {
        String codeBlock = code == null ? "" : """
                <p style="margin:20px 0 0;padding:16px;background:#edf4ee;color:#30543d;border-radius:8px;
                          font:700 28px/1.3 monospace;letter-spacing:4px;text-align:center">%s</p>
                """.formatted(HtmlUtils.htmlEscape(code));

        return """
                <!doctype html>
                <html lang="ko">
                <head><meta charset="UTF-8"><meta name="viewport" content="width=device-width,initial-scale=1"></head>
                <body style="margin:0;background:#f3f6f3;color:#26342b;font-family:Arial,'Apple SD Gothic Neo',sans-serif">
                  <table role="presentation" width="100%%" cellspacing="0" cellpadding="0" bgcolor="#f3f6f3">
                    <tr><td align="center" style="padding:28px 12px">
                      <table role="presentation" width="100%%" cellspacing="0" cellpadding="0" bgcolor="#ffffff"
                             style="max-width:480px;border:1px solid #dce5dc;border-radius:12px;text-align:left">
                        <tr><td style="padding:28px 24px">
                          <p style="margin:0 0 18px;color:#30543d;font-size:15px;font-weight:700;letter-spacing:2px">SALUS</p>
                          <h1 style="margin:0 0 12px;font-size:22px;line-height:1.4">%s</h1>
                          <p style="margin:0;font-size:15px;line-height:1.65">%s</p>
                          %s
                          <p style="margin:22px 0 0;padding-top:14px;border-top:1px solid #dce5dc;
                                    color:#626862;font-size:13px;line-height:1.65">%s</p>
                        </td></tr>
                      </table>
                    </td></tr>
                  </table>
                </body>
                </html>
                """.formatted(HtmlUtils.htmlEscape(title), HtmlUtils.htmlEscape(body).replace("\n", "<br>"),
                codeBlock, HtmlUtils.htmlEscape(notice));
    }

    /** 메일 발송 설정이 없거나 보내지 못했습니다. */
    public static class MailUnavailableException extends RuntimeException {
    }
}
