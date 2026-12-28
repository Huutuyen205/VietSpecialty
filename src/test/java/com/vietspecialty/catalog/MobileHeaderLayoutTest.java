package com.vietspecialty.catalog;

import com.vietspecialty.domain.entity.User;
import com.vietspecialty.domain.enums.Role;
import com.vietspecialty.domain.enums.UserStatus;
import com.vietspecialty.repository.UserRepository;
import com.vietspecialty.security.CustomUserDetails;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class MobileHeaderLayoutTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private UserRepository userRepository;
    @Autowired private PasswordEncoder passwordEncoder;

    private CustomUserDetails buildUser(String prefix, Role role) {
        User u = userRepository.save(User.builder()
                .fullName("Mobile User " + prefix)
                .email("mob_" + prefix + "_" + UUID.randomUUID().toString().substring(0, 8) + "@vietspecialty.vn")
                .passwordHash(passwordEncoder.encode("Password123@"))
                .phone("0912345678")
                .role(role)
                .status(UserStatus.ACTIVE)
                .build());
        return new CustomUserDetails(u);
    }

    @Test
    @DisplayName("Giao diện điện thoại: ngăn kéo menu được x-teleport ra body, đóng bằng X/chạm ngoài/Escape và đủ liên kết trong drawer cho khách, người mua, người bán, quản trị viên")
    void mobileDrawerTeleportedAndAllRoleActionsReachable() throws Exception {
        String guestHtml = mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<template x-teleport=\"body\">")))
                .andExpect(content().string(containsString("id=\"mobile-nav-drawer\"")))
                .andExpect(content().string(containsString("id=\"mobile-drawer-close\"")))
                .andExpect(content().string(containsString("@click.self=\"mobileMenuOpen = false\"")))
                .andExpect(content().string(containsString("@keydown.escape.window=\"mobileMenuOpen = false\"")))
                .andExpect(content().string(containsString("/wishlist")))
                .andExpect(content().string(containsString("/login")))
                .andExpect(content().string(containsString("/register")))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        CustomUserDetails buyer = buildUser("buyer", Role.USER);
        String buyerHtml = mockMvc.perform(get("/").with(user(buyer)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("<template x-teleport=\"body\">")))
                .andExpect(content().string(containsString("/account/profile")))
                .andExpect(content().string(containsString("/orders")))
                .andExpect(content().string(containsString("/account/addresses")))
                .andExpect(content().string(containsString("/account/shop-registration")))
                .andExpect(content().string(containsString("/logout")))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        CustomUserDetails seller = buildUser("seller", Role.SELLER);
        String sellerHtml = mockMvc.perform(get("/").with(user(seller)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/seller/dashboard")))
                .andExpect(content().string(containsString("/logout")))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        CustomUserDetails admin = buildUser("admin", Role.ADMIN);
        String adminHtml = mockMvc.perform(get("/").with(user(admin)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/admin/dashboard")))
                .andExpect(content().string(containsString("/admin/shops")))
                .andExpect(content().string(containsString("/logout")))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        // Đảm bảo drawer nằm trong <template x-teleport="body"> chứ không phải trực tiếp là fixed inset-0 con của <header>
        int teleportIdx = buyerHtml.indexOf("<template x-teleport=\"body\">");
        int drawerIdx = buyerHtml.indexOf("id=\"mobile-nav-drawer\"");
        int closeTemplateIdx = buyerHtml.indexOf("</template>", drawerIdx);
        assertTrue(teleportIdx > 0 && drawerIdx > teleportIdx && closeTemplateIdx > drawerIdx,
                "mobile-nav-drawer phải nằm bên trong <template x-teleport=\"body\">");

        String dumpDir = System.getProperty("dump.html.dir");
        if (dumpDir != null && !dumpDir.isBlank()) {
            Path dir = Path.of(dumpDir);
            Files.createDirectories(dir);
            Files.writeString(dir.resolve("guest.html"), guestHtml, StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("buyer.html"), buyerHtml, StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("seller.html"), sellerHtml, StandardCharsets.UTF_8);
            Files.writeString(dir.resolve("admin.html"), adminHtml, StandardCharsets.UTF_8);
        }
    }
}
