package com.vietspecialty.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.io.ClassPathResource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;

class DemoPasswordTest {

    private static String resolve(String configured) {
        AppProperties props = new AppProperties();
        if (configured != null) {
            props.setDemoPassword(configured);
        }
        return new DataInitializer(null, null, null, null, null, null, null, null, props).resolveDemoPassword();
    }

    @Test
    @DisplayName("Mặc định (máy cá nhân) giữ mật khẩu mẫu; để trống thì ngẫu nhiên; có cấu hình thì dùng đúng")
    void resolvesDemoPassword() {
        assertEquals("Password123@", resolve(null));
        assertEquals("Rieng#2026", resolve("Rieng#2026"));
        assertNotEquals("Password123@", resolve(""));
        assertNotEquals(resolve(""), resolve(""));
    }

    @Test
    @DisplayName("Profile prod không có mật khẩu mặc định cho admin và tài khoản mẫu")
    void prodHasNoPublicDefaults() throws Exception {
        var source = new YamlPropertySourceLoader()
                .load("prod", new ClassPathResource("application-prod.yml")).get(0);
        assertEquals("${ADMIN_PASSWORD}", source.getProperty("app.admin.password"));
        assertEquals("${DEMO_PASSWORD:}", source.getProperty("app.demo-password"));
    }
}
