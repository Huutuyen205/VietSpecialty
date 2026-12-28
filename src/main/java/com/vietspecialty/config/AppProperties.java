package com.vietspecialty.config;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

import java.math.BigDecimal;

@Getter
@Setter
@Validated
@ConfigurationProperties(prefix = "app")
public class AppProperties {

    @NotBlank
    private String baseUrl = "http://localhost:8080";

    private boolean seedDemo = true;

    /** Mật khẩu các tài khoản mẫu (buyer, seller_*). Để trống thì sinh ngẫu nhiên, không ai đăng nhập được. */
    private String demoPassword = "Password123@";

    private Admin admin = new Admin();
    private Shipping shipping = new Shipping();
    private Order order = new Order();
    private Storage storage = new Storage();
    private Vnpay vnpay = new Vnpay();
    private Google google = new Google();
    private Ai ai = new Ai();
    private PasswordReset passwordReset = new PasswordReset();

    /** Quên mật khẩu: hạn token & mã 6 số, giới hạn số lần thử/yêu cầu, tên người gửi và cờ ghi log phát triển. */
    @Getter
    @Setter
    public static class PasswordReset {
        private int tokenTtlMinutes = 30;
        private int codeTtlMinutes = 10;
        private int codeMaxAttempts = 5;
        private int maxRequestsPerHour = 3;
        private int maxCodeAttemptsPerIpPerHour = 20;
        private String fromName = "VietSpecialty";
        private boolean logLinks = false;
    }

    @Getter
    @Setter
    public static class Admin {
        private String email = "admin@vietspecialty.vn";
        private String password = "Admin@123456";
    }

    @Getter
    @Setter
    public static class Shipping {
        @NotNull
        private BigDecimal standardFee = new BigDecimal("30000");
        @NotNull
        private BigDecimal expressFee = new BigDecimal("50000");
        @NotNull
        private BigDecimal freeStandardThreshold = new BigDecimal("500000");
    }

    @Getter
    @Setter
    public static class Order {
        private int paymentTimeoutMinutes = 15;
        private int autoDeliverDays = 7;
    }

    @Getter
    @Setter
    public static class Storage {
        private String provider = "local";
        private String localDir = "./uploads";
        private int maxImagesPerProduct = 8;
        private String cloudinaryUrl = "";
    }

    @Getter
    @Setter
    public static class Vnpay {
        private String tmnCode = "VIETSPEC";
        private String hashSecret = "VIETSPECIALTYSANDBOXSECRETKEY2026";
        private String payUrl = "https://sandbox.vnpayment.vn/paymentv2/vpcpay.html";
        private String returnUrl = "http://localhost:8080/payment/vnpay/return";
        private boolean processOnReturn = true;
        private boolean localSandboxEnabled = true;
        private String qrBankCode = "";
        private String qrAccountNo = "";
        private String qrAccountName = "";
        private String qrTemplate = "compact2";

        public String getTmnCode() {
            return (tmnCode == null || tmnCode.isBlank()) ? "VIETSPEC" : tmnCode;
        }

        public String getHashSecret() {
            return (hashSecret == null || hashSecret.isBlank()) ? "VIETSPECIALTYSANDBOXSECRETKEY2026" : hashSecret;
        }
    }

    @Getter
    @Setter
    public static class Google {
        private String clientId = "";
        private String clientSecret = "";
        private String redirectUri = "http://localhost:8080/auth/google/callback";
    }

    @Getter
    @Setter
    public static class Ai {
        private String provider = "gemini";
        private Gemini gemini = new Gemini();
        private Chat chat = new Chat();

        @Getter
        @Setter
        public static class Gemini {
            private String apiKey = "";
            private String model = "gemini-3.8-flash";
            private int timeoutSeconds = 20;
        }

        @Getter
        @Setter
        public static class Chat {
            private int maxLength = 500;
            private int historySize = 10;
            private int rateLimit = 15;
            private int rateWindowMinutes = 5;
        }
    }
}

