package com.vietspecialty.service.mail;

import org.springframework.context.annotation.Condition;
import org.springframework.context.annotation.ConditionContext;
import org.springframework.core.type.AnnotatedTypeMetadata;

/** Chỉ kích hoạt bộ gửi SMTP khi cả spring.mail.username và spring.mail.password đều khác rỗng. */
public class OnSmtpCredentialsConfiguredCondition implements Condition {

    @Override
    public boolean matches(ConditionContext context, AnnotatedTypeMetadata metadata) {
        String username = context.getEnvironment().getProperty("spring.mail.username");
        String password = context.getEnvironment().getProperty("spring.mail.password");
        if (username == null || username.isBlank() || password == null) {
            return false;
        }
        return !password.replaceAll("\\s+", "").isEmpty();
    }
}
