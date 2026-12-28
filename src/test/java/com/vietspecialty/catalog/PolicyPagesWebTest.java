package com.vietspecialty.catalog;

import com.vietspecialty.domain.entity.Product;
import com.vietspecialty.domain.enums.ProductStatus;
import com.vietspecialty.repository.ProductRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
@Transactional
class PolicyPagesWebTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private ProductRepository productRepository;

    @Test
    @DisplayName("Hai trang chính sách mở công khai không cần đăng nhập, liên kết đúng từ chân trang và từ tab chính sách trang chi tiết sản phẩm")
    void policyPagesArePublicLinkedFromFooterAndProductDetailAndMatchOrderButtons() throws Exception {
        // 1. Chân trang trên trang chủ trỏ tới 2 đường dẫn thật, không còn trỏ về href="/"
        String homeHtml = mockMvc.perform(get("/"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("/policies/return-and-inspection")))
                .andExpect(content().string(containsString("/policies/packaging-standards")))
                .andReturn().getResponse().getContentAsString();

        assertFalse(homeHtml.contains("href=\"/\" class=\"hover:text-primary-600 transition\">Chính sách kiểm hàng"),
                "Chân trang không được trỏ link Chính sách kiểm hàng & Đổi trả về trang chủ");
        assertFalse(homeHtml.contains("href=\"/\" class=\"hover:text-primary-600 transition\">Quy chuẩn đóng gói"),
                "Chân trang không được trỏ link Quy chuẩn đóng gói đặc sản về trang chủ");

        // 2. Trang chi tiết sản phẩm cũng gắn link Chính sách kiểm hàng & Đổi trả trong tab chính sách
        Product sample = productRepository.findAllByStatusWithDetails(ProductStatus.ACTIVE).stream()
                .findFirst().orElseThrow();
        String detailHtml = mockMvc.perform(get("/products/" + sample.getSlug()))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        int policyTabIdx = detailHtml.indexOf("activeTab === 'policy'");
        assertTrue(policyTabIdx > 0, "Phải tìm thấy khối tab chính sách trên trang sản phẩm");
        String policyTabSection = detailHtml.substring(policyTabIdx);
        assertTrue(policyTabSection.contains("/policies/return-and-inspection"),
                "Tab chính sách trên trang chi tiết sản phẩm phải có liên kết tới /policies/return-and-inspection");

        // 3. Trang Chính sách kiểm hàng & Đổi trả mở công khai (200 OK) và nêu khớp tên nút thực tế trên trang đơn hàng
        mockMvc.perform(get("/policies/return-and-inspection"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Chính sách kiểm hàng")))
                .andExpect(content().string(containsString("Đơn mua của tôi")))
                .andExpect(content().string(containsString("Đơn hàng của tôi")))
                .andExpect(content().string(containsString("Chi tiết đơn hàng")))
                .andExpect(content().string(containsString("Hủy đơn hàng")))
                .andExpect(content().string(containsString("Xác nhận hủy")))
                .andExpect(content().string(containsString("Đã nhận được hàng")))
                .andExpect(content().string(containsString("Đã nhận đủ hàng")))
                .andExpect(content().string(containsString("Yêu cầu hoàn tiền")))
                .andExpect(content().string(containsString("Xác nhận gửi yêu cầu")))
                .andExpect(content().string(containsString("Chờ thanh toán")))
                .andExpect(content().string(containsString("Chờ xác nhận")))
                .andExpect(content().string(containsString("Đã thanh toán")))
                .andExpect(content().string(containsString("Đã giao hàng")))
                .andExpect(content().string(containsString("5 đến 500 ký tự")))
                .andExpect(content().string(containsString("48 giờ")));

        // 4. Trang Quy chuẩn đóng gói đặc sản mở công khai (200 OK) và khớp biểu phí ship + gói quà thực tế
        mockMvc.perform(get("/policies/packaging-standards"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Quy chuẩn đóng gói")))
                .andExpect(content().string(containsString("30.000₫")))
                .andExpect(content().string(containsString("50.000₫")))
                .andExpect(content().string(containsString("500.000₫")))
                .andExpect(content().string(containsString("Hộp quà truyền thống")))
                .andExpect(content().string(containsString("Hộp tre đan cao cấp")))
                .andExpect(content().string(containsString("25.000₫")))
                .andExpect(content().string(containsString("/policies/return-and-inspection")));
    }
}
