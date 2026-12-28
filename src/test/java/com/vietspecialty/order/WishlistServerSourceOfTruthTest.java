package com.vietspecialty.order;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.vietspecialty.domain.entity.Product;
import com.vietspecialty.domain.entity.User;
import com.vietspecialty.domain.enums.ProductStatus;
import com.vietspecialty.domain.enums.Role;
import com.vietspecialty.domain.enums.UserStatus;
import com.vietspecialty.repository.ProductRepository;
import com.vietspecialty.repository.UserRepository;
import com.vietspecialty.repository.WishlistRepository;
import com.vietspecialty.security.CustomUserDetails;
import jakarta.persistence.EntityManagerFactory;
import jakarta.servlet.http.HttpSession;
import jakarta.servlet.http.HttpSessionEvent;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.web.servlet.ServletListenerRegistrationBean;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.HttpSessionMutexListener;
import org.springframework.web.util.WebUtils;

import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasItems;
import static org.hamcrest.Matchers.hasSize;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("dev")
class WishlistServerSourceOfTruthTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ProductRepository productRepository;

    @Autowired
    private WishlistRepository wishlistRepository;

    @Autowired
    private PasswordEncoder passwordEncoder;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private ServletListenerRegistrationBean<HttpSessionMutexListener> sessionMutexListenerBean;

    private void cleanupUser(User u) {
        if (u != null && u.getId() != null) {
            transactionTemplate.executeWithoutResult(status -> {
                wishlistRepository.deleteAllByUserId(u.getId());
                userRepository.deleteById(u.getId());
            });
        }
    }

    private User createFreshBuyer(String prefix, String rawPassword) {
        String uid = UUID.randomUUID().toString().substring(0, 8);
        return userRepository.save(User.builder()
                .fullName("Buyer " + prefix)
                .email(prefix + "_" + uid + "@vietspecialty.vn")
                .passwordHash(passwordEncoder.encode(rawPassword))
                .phone("0912345678")
                .role(Role.USER)
                .status(UserStatus.ACTIVE)
                .build());
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("Wishlist giữ nguyên qua đăng xuất/đăng nhập, gộp danh sách khách không mất mục cũ, render tim và số đếm từ server")
    void wishlistSurvivesLogoutLoginMergesGuestAndRendersServerTruth() throws Exception {
        String rawPassword = "Password123@";
        User buyer = null;
        User googleBuyer = null;
        try {
            buyer = createFreshBuyer("wl_login", rawPassword);
            googleBuyer = createFreshBuyer("wl_google", rawPassword);

            List<Product> activeProducts = productRepository.findAllByStatusWithDetails(ProductStatus.ACTIVE).stream()
                    .filter(p -> p.getStock() != null && p.getStock() > 0)
                    .limit(4)
                    .toList();
            assertTrue(activeProducts.size() >= 4, "Cần ít nhất 4 sản phẩm đang bán để kiểm thử");
            Product p1 = activeProducts.get(0);
            Product p2 = activeProducts.get(1);
            Product p3 = activeProducts.get(2);
            Product p4 = activeProducts.get(3);

            // 1. Đăng nhập lần 1, lưu P1 & P2 trên server
            MockHttpSession firstLoginSession = new MockHttpSession();
            MvcResult loginRes1 = mockMvc.perform(post("/login")
                            .session(firstLoginSession)
                            .with(csrf())
                            .param("email", buyer.getEmail())
                            .param("password", rawPassword))
                    .andExpect(status().is3xxRedirection())
                    .andReturn();
            MockHttpSession authedSession1 = (MockHttpSession) loginRes1.getRequest().getSession(false);
            assertNotNull(authedSession1);

            mockMvc.perform(post("/api/wishlist/toggle/" + p1.getId())
                            .session(authedSession1)
                            .with(csrf())
                            .header("X-Wishlist-Owner", buyer.getEmail()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.added").value(true))
                    .andExpect(jsonPath("$.count").value(1))
                    .andExpect(jsonPath("$.ids", hasSize(1)))
                    .andExpect(jsonPath("$.message").value("Đã thêm đặc sản vào danh sách yêu thích"));

            mockMvc.perform(post("/api/wishlist/toggle/" + p2.getId())
                            .session(authedSession1)
                            .with(csrf())
                            .header("X-Wishlist-Owner", buyer.getEmail()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.added").value(true))
                    .andExpect(jsonPath("$.count").value(2))
                    .andExpect(jsonPath("$.ids", hasItems(p1.getId().intValue(), p2.getId().intValue())));

            // 2. Đăng xuất (session bị hủy, DB vẫn giữ P1 & P2)
            mockMvc.perform(post("/logout")
                            .session(authedSession1)
                            .with(csrf()))
                    .andExpect(status().is3xxRedirection())
                    .andExpect(redirectedUrl("/login?logout"));
            assertEquals(2, wishlistRepository.findProductIdsByUserId(buyer.getId()).size());

            // 3. Khách vãng lai trên session mới thả tim P2 (trùng) và P3 (mới)
            MockHttpSession guestSession = new MockHttpSession();
            mockMvc.perform(post("/api/wishlist/toggle/" + p2.getId())
                            .session(guestSession)
                            .with(csrf())
                            .header("X-Wishlist-Owner", "guest"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.added").value(true))
                    .andExpect(jsonPath("$.count").value(1));

            mockMvc.perform(post("/api/wishlist/toggle/" + p3.getId())
                            .session(guestSession)
                            .with(csrf())
                            .header("X-Wishlist-Owner", "guest"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.added").value(true))
                    .andExpect(jsonPath("$.count").value(2));

            // Trang chi tiết cho khách vãng lai vẽ sẵn tim đã chọn cho P3 và tim rỗng cho P1
            String guestP3Html = mockMvc.perform(get("/products/" + p3.getSlug()).session(guestSession))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("data-wishlist-count=\"2\"")))
                    .andReturn().getResponse().getContentAsString();
            assertButtonWishlisted(guestP3Html, p3.getId(), true);

            String guestP1Html = mockMvc.perform(get("/products/" + p1.getSlug()).session(guestSession))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertButtonWishlisted(guestP1Html, p1.getId(), false);

            // 4. Đăng nhập lại trên cùng guestSession -> gộp P3 vào DB, giữ nguyên P1 & P2 (tổng = 3)
            MvcResult loginRes2 = mockMvc.perform(post("/login")
                            .session(guestSession)
                            .with(csrf())
                            .param("email", buyer.getEmail())
                            .param("password", rawPassword))
                    .andExpect(status().is3xxRedirection())
                    .andReturn();
            HttpSession authedSession2 = loginRes2.getRequest().getSession(false);
            assertNotNull(authedSession2);
            assertNull(authedSession2.getAttribute("VS_WISHLIST_IDS"),
                    "Sau khi gộp vào DB khi đăng nhập, khóa session khách phải được dọn sạch");

            List<Long> savedAfterMerge = wishlistRepository.findProductIdsByUserId(buyer.getId());
            assertEquals(3, savedAfterMerge.size());
            assertTrue(savedAfterMerge.containsAll(List.of(p1.getId(), p2.getId(), p3.getId())));

            // 5. Kiểm tra server render đúng số đếm = 3 và trạng thái tim trên trang chủ, chi tiết, bản đồ đặc sản, trang yêu thích
            MockHttpSession mockAuthed2 = (MockHttpSession) authedSession2;
            mockMvc.perform(get("/").session(mockAuthed2))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("data-wl-owner=\"" + buyer.getEmail() + "\"")))
                    .andExpect(content().string(containsString("data-wishlist-count=\"3\"")));

            String authedP1Detail = mockMvc.perform(get("/products/" + p1.getSlug()).session(mockAuthed2))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("data-wishlist-count=\"3\"")))
                    .andReturn().getResponse().getContentAsString();
            assertButtonWishlisted(authedP1Detail, p1.getId(), true);

            String authedP4Detail = mockMvc.perform(get("/products/" + p4.getSlug()).session(mockAuthed2))
                    .andExpect(status().isOk())
                    .andReturn().getResponse().getContentAsString();
            assertButtonWishlisted(authedP4Detail, p4.getId(), false);

            String exploreHtml = mockMvc.perform(get("/explore")
                            .param("province", p1.getProvince().getSlug())
                            .session(mockAuthed2))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("data-wishlist-count=\"3\"")))
                    .andReturn().getResponse().getContentAsString();
            assertButtonWishlisted(exploreHtml, p1.getId(), true);

            String wishlistHtml = mockMvc.perform(get("/wishlist").session(mockAuthed2))
                    .andExpect(status().isOk())
                    .andExpect(model().attribute("wishlistProducts", hasSize(3)))
                    .andExpect(content().string(containsString("data-wishlist-count=\"3\"")))
                    .andReturn().getResponse().getContentAsString();
            assertButtonWishlisted(wishlistHtml, p1.getId(), true);
            assertButtonWishlisted(wishlistHtml, p2.getId(), true);
            assertButtonWishlisted(wishlistHtml, p3.getId(), true);

            // 6. Bấm vào tim đã lưu (P3) -> bỏ lưu (added=false, count=2), tải trang kế tiếp không bị hồi sinh từ session
            mockMvc.perform(post("/api/wishlist/toggle/" + p3.getId())
                            .session(mockAuthed2)
                            .with(csrf())
                            .header("X-Wishlist-Owner", buyer.getEmail()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.success").value(true))
                    .andExpect(jsonPath("$.added").value(false))
                    .andExpect(jsonPath("$.count").value(2))
                    .andExpect(jsonPath("$.message").value("Đã bỏ khỏi danh sách yêu thích"));

            String afterUnheartP3 = mockMvc.perform(get("/products/" + p3.getSlug()).session(mockAuthed2))
                    .andExpect(status().isOk())
                    .andExpect(content().string(containsString("data-wishlist-count=\"2\"")))
                    .andReturn().getResponse().getContentAsString();
            assertButtonWishlisted(afterUnheartP3, p3.getId(), false);

            // 7. Google login cũng gộp danh sách khách vãng lai mà không mất mục cũ
            MockHttpSession googleInitSession = new MockHttpSession();
            mockMvc.perform(post("/api/wishlist/toggle/" + p1.getId())
                            .session(googleInitSession)
                            .with(csrf()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.added").value(true));

            CustomUserDetails googleDetails = new CustomUserDetails(googleBuyer);
            mockMvc.perform(post("/api/wishlist/toggle/" + p2.getId())
                            .with(user(googleDetails))
                            .with(csrf()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.count").value(1));

            mockMvc.perform(post("/auth/google/confirm")
                            .session(googleInitSession)
                            .with(csrf())
                            .param("email", googleBuyer.getEmail())
                            .param("fullName", googleBuyer.getFullName())
                            .param("googleId", "gid_" + UUID.randomUUID()))
                    .andExpect(status().is3xxRedirection());

            List<Long> googleMerged = wishlistRepository.findProductIdsByUserId(googleBuyer.getId());
            assertEquals(2, googleMerged.size());
            assertTrue(googleMerged.containsAll(List.of(p1.getId(), p2.getId())));
        } finally {
            cleanupUser(buyer);
            cleanupUser(googleBuyer);
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("Lỗi 403 CSRF hoặc hết hạn phiên trả lỗi rõ ràng, không làm thay đổi trạng thái yêu thích trên server")
    void failedToggleOnCsrf403OrExpiredOwnerLeavesWishlistUntouched() throws Exception {
        User buyer = null;
        try {
            buyer = createFreshBuyer("wl_err", "Password123@");
            CustomUserDetails buyerDetails = new CustomUserDetails(buyer);

            Product p1 = productRepository.findAll().stream()
                    .filter(p -> p.getStatus() == ProductStatus.ACTIVE)
                    .findFirst().orElseThrow();

            // Lưu trước P1 cho buyer
            mockMvc.perform(post("/api/wishlist/toggle/" + p1.getId())
                            .with(user(buyerDetails))
                            .with(csrf()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.added").value(true));
            assertTrue(wishlistRepository.existsByUserIdAndProductId(buyer.getId(), p1.getId()));

            // 1. Thiếu CSRF -> 403 JSON, mục P1 vẫn còn nguyên trong DB
            mockMvc.perform(post("/api/wishlist/toggle/" + p1.getId())
                            .with(user(buyerDetails)))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.success").value(false));
            assertTrue(wishlistRepository.existsByUserIdAndProductId(buyer.getId(), p1.getId()));

            // 2. Trang cũ vẫn mang X-Wishlist-Owner của buyer nhưng phiên đã hết hạn (trở thành guest) -> 401 JSON, không ghi nhầm sang guest session
            MockHttpSession expiredToGuestSession = new MockHttpSession();
            mockMvc.perform(post("/api/wishlist/toggle/" + p1.getId())
                            .session(expiredToGuestSession)
                            .with(csrf())
                            .header("X-Wishlist-Owner", buyer.getEmail()))
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.success").value(false));
            assertNull(expiredToGuestSession.getAttribute("VS_WISHLIST_IDS"));
            assertTrue(wishlistRepository.existsByUserIdAndProductId(buyer.getId(), p1.getId()));
        } finally {
            cleanupUser(buyer);
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("Trang danh sách sản phẩm chỉ chạy đúng 1 truy vấn wishlist cho toàn trang, không truy vấn theo từng thẻ")
    void productsCatalogRunsSingleWishlistQueryInsteadOfOnePerCard() throws Exception {
        User buyer = null;
        try {
            buyer = createFreshBuyer("wl_perf", "Password123@");
            CustomUserDetails buyerDetails = new CustomUserDetails(buyer);

            List<Product> products = productRepository.findAll().stream()
                    .filter(p -> p.getStatus() == ProductStatus.ACTIVE)
                    .limit(2)
                    .toList();
            for (Product p : products) {
                mockMvc.perform(post("/api/wishlist/toggle/" + p.getId())
                                .with(user(buyerDetails))
                                .with(csrf()))
                        .andExpect(status().isOk());
            }

            SessionFactory sessionFactory = entityManagerFactory.unwrap(SessionFactory.class);
            Statistics stats = sessionFactory.getStatistics();
            boolean prevEnabled = stats.isStatisticsEnabled();
            stats.setStatisticsEnabled(true);
            try {
                // Warm up 1 request rồi đo chính xác số câu truy vấn trên trang /products có >= 12 thẻ
                mockMvc.perform(get("/products").with(user(buyerDetails)))
                        .andExpect(status().isOk());

                stats.clear();
                String html = mockMvc.perform(get("/products").with(user(buyerDetails)))
                        .andExpect(status().isOk())
                        .andExpect(content().string(containsString("data-wishlist-count=\"2\"")))
                        .andReturn().getResponse().getContentAsString();

                int cardButtons = countOccurrences(html, "data-wishlist-id=\"");
                assertTrue(cardButtons >= 8, "Trang /products phải hiển thị nhiều thẻ sản phẩm, thực tế: " + cardButtons);

                // Tổng số câu SQL của toàn bộ trang /products (sản phẩm + bộ lọc + 1 query wishlist) phải nhỏ hơn số thẻ sản phẩm
                long totalStatements = stats.getPrepareStatementCount();
                assertTrue(totalStatements > 0 && totalStatements < cardButtons,
                        "Không được chạy 1 query cho mỗi thẻ sản phẩm (số thẻ=" + cardButtons + ", tổng SQL toàn trang=" + totalStatements + ")");
            } finally {
                stats.setStatisticsEnabled(prevEnabled);
            }
        } finally {
            cleanupUser(buyer);
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("Song song khách vãng lai: N yêu cầu đồng thời trên cùng session giữ đủ N món, phản hồi cuối cùng đủ N id, bấm trùng 1 món không gây 5xx")
    void guestParallelTogglesSaveAllProductsAndHandleSameProductWithout5xx() throws Exception {
        List<Product> activeProducts = productRepository.findAllByStatusWithDetails(ProductStatus.ACTIVE).stream()
                .filter(p -> p.getStock() != null && p.getStock() > 0)
                .limit(7)
                .toList();
        assertTrue(activeProducts.size() >= 7, "Cần ít nhất 7 sản phẩm đang bán để kiểm thử song song");
        List<Product> batch = activeProducts.subList(0, 6);
        Product duplicateTarget = activeProducts.get(6);

        MockHttpSession backingSession = new MockHttpSession();
        assertNotNull(sessionMutexListenerBean);
        assertNotNull(sessionMutexListenerBean.getListener());
        sessionMutexListenerBean.getListener().sessionCreated(new HttpSessionEvent(backingSession));
        assertNotNull(backingSession.getAttribute(WebUtils.SESSION_MUTEX_ATTRIBUTE),
                "HttpSessionMutexListener phải khởi tạo SESSION_MUTEX_ATTRIBUTE trên session");

        int n = batch.size();
        ExecutorService pool = Executors.newFixedThreadPool(n);
        try {
            CyclicBarrier barrier = new CyclicBarrier(n);
            List<Callable<ToggleHttpResult>> tasks = new ArrayList<>();
            for (Product p : batch) {
                tasks.add(() -> {
                    // Mỗi request nhận một facade MockHttpSession riêng trỏ chung bảng attribute như StandardSessionFacade của Tomcat
                    MockHttpSession perRequestFacade = new DelegatingMockHttpSession(backingSession);
                    barrier.await(10, TimeUnit.SECONDS);
                    MvcResult res = mockMvc.perform(post("/api/wishlist/toggle/" + p.getId())
                                    .session(perRequestFacade)
                                    .with(csrf())
                                    .header("X-Wishlist-Owner", "guest"))
                            .andReturn();
                    return parseToggleResult(res);
                });
            }

            List<Future<ToggleHttpResult>> futures = tasks.stream().map(pool::submit).toList();
            List<ToggleHttpResult> results = new ArrayList<>();
            for (Future<ToggleHttpResult> f : futures) {
                results.add(f.get(15, TimeUnit.SECONDS));
            }

            Set<Long> expectedIds = new HashSet<>(batch.stream().map(Product::getId).toList());
            List<Integer> counts = new ArrayList<>();
            ToggleHttpResult maxSnapshotResult = null;
            for (ToggleHttpResult r : results) {
                assertEquals(200, r.status(), "Mọi request song song phải trả 200 OK");
                assertTrue(r.success(), "success phải là true");
                assertTrue(r.added(), "Mỗi sản phẩm khác nhau phải trả added=true");
                counts.add(r.count());
                if (maxSnapshotResult == null || r.count() > maxSnapshotResult.count()) {
                    maxSnapshotResult = r;
                }
            }
            counts.sort(Integer::compareTo);
            assertEquals(List.of(1, 2, 3, 4, 5, 6), counts,
                    "Các phản hồi song song của khách phải được tuần tự hóa theo mutex với số lượng tăng dần 1..N: " + counts);
            assertNotNull(maxSnapshotResult);
            assertEquals(n, maxSnapshotResult.ids().size());
            assertEquals(expectedIds, new HashSet<>(maxSnapshotResult.ids()),
                    "Phản hồi của lượt cập nhật cuối phải chứa đầy đủ cả N sản phẩm");

            // Kiểm tra trạng thái cuối qua GET /api/wishlist/ids
            MvcResult finalRes = mockMvc.perform(get("/api/wishlist/ids")
                            .session(new DelegatingMockHttpSession(backingSession)))
                    .andExpect(status().isOk())
                    .andReturn();
            ToggleHttpResult finalState = parseToggleResult(finalRes);
            assertEquals(n, finalState.count());
            assertEquals(expectedIds, new HashSet<>(finalState.ids()));

            // Cùng một sản phẩm gửi 2 lần song song -> không bao giờ 5xx, 1 lần thêm và 1 lần bỏ
            CyclicBarrier dupBarrier = new CyclicBarrier(2);
            List<Future<ToggleHttpResult>> dupFutures = List.of(
                    pool.submit(() -> {
                        dupBarrier.await(10, TimeUnit.SECONDS);
                        return parseToggleResult(mockMvc.perform(post("/api/wishlist/toggle/" + duplicateTarget.getId())
                                        .session(new DelegatingMockHttpSession(backingSession))
                                        .with(csrf())
                                        .header("X-Wishlist-Owner", "guest"))
                                .andReturn());
                    }),
                    pool.submit(() -> {
                        dupBarrier.await(10, TimeUnit.SECONDS);
                        return parseToggleResult(mockMvc.perform(post("/api/wishlist/toggle/" + duplicateTarget.getId())
                                        .session(new DelegatingMockHttpSession(backingSession))
                                        .with(csrf())
                                        .header("X-Wishlist-Owner", "guest"))
                                .andReturn());
                    })
            );
            ToggleHttpResult d1 = dupFutures.get(0).get(15, TimeUnit.SECONDS);
            ToggleHttpResult d2 = dupFutures.get(1).get(15, TimeUnit.SECONDS);
            assertTrue(d1.status() < 500 && d2.status() < 500, "Không được trả lỗi 5xx khi bấm trùng song song");
            assertEquals(200, d1.status());
            assertEquals(200, d2.status());
            assertTrue(d1.success() && d2.success());
            assertNotEquals(d1.added(), d2.added(), "Hai lượt toggle song song cùng sản phẩm phải gồm 1 lần thêm và 1 lần bỏ");
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    @DisplayName("Song song đã đăng nhập: N yêu cầu đồng thời khóa theo user, đọc snapshot sau khi khóa (đủ 1..N, phản hồi cuối đủ N id), bấm trùng 2 tab không gây 500")
    void signedInParallelTogglesSerializeSnapshotsAndHandleSameProductWithout5xx() throws Exception {
        User buyer = null;
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            buyer = createFreshBuyer("wl_parallel", "Password123@");
            CustomUserDetails buyerDetails = new CustomUserDetails(buyer);
            String ownerEmail = buyer.getEmail();

            List<Product> activeProducts = productRepository.findAllByStatusWithDetails(ProductStatus.ACTIVE).stream()
                    .filter(p -> p.getStock() != null && p.getStock() > 0)
                    .limit(7)
                    .toList();
            assertTrue(activeProducts.size() >= 7, "Cần ít nhất 7 sản phẩm đang bán để kiểm thử song song");
            List<Product> batch = activeProducts.subList(0, 6);
            Product duplicateTarget = activeProducts.get(6);

            int n = batch.size();
            CyclicBarrier barrier = new CyclicBarrier(n);
            List<Callable<ToggleHttpResult>> tasks = new ArrayList<>();
            for (Product p : batch) {
                tasks.add(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    MvcResult res = mockMvc.perform(post("/api/wishlist/toggle/" + p.getId())
                                    .with(user(buyerDetails))
                                    .with(csrf())
                                    .header("X-Wishlist-Owner", ownerEmail))
                            .andReturn();
                    return parseToggleResult(res);
                });
            }

            List<Future<ToggleHttpResult>> futures = tasks.stream().map(pool::submit).toList();
            List<ToggleHttpResult> results = new ArrayList<>();
            for (Future<ToggleHttpResult> f : futures) {
                results.add(f.get(20, TimeUnit.SECONDS));
            }

            Set<Long> expectedIds = new HashSet<>(batch.stream().map(Product::getId).toList());
            List<Integer> counts = new ArrayList<>();
            ToggleHttpResult lastCommittedSnapshot = null;
            for (ToggleHttpResult r : results) {
                assertEquals(200, r.status(), "Mọi request song song đã đăng nhập phải trả 200 OK");
                assertTrue(r.success(), "success phải là true");
                assertTrue(r.added(), "Mỗi sản phẩm mới phải trả added=true");
                counts.add(r.count());
                if (lastCommittedSnapshot == null || r.count() > lastCommittedSnapshot.count()) {
                    lastCommittedSnapshot = r;
                }
            }

            // Nếu đọc snapshot trước khi khóa dưới REPEATABLE READ thì các request sẽ trả [1, 1, 1...]; tuần tự đúng phải là [1, 2, 3, 4, 5, 6]
            counts.sort(Integer::compareTo);
            assertEquals(List.of(1, 2, 3, 4, 5, 6), counts,
                    "Snapshot ids/count phải được đọc sau khi giữ khóa dòng user và thấy các giao dịch vừa commit: " + counts);
            assertNotNull(lastCommittedSnapshot);
            assertEquals(n, lastCommittedSnapshot.ids().size());
            assertEquals(expectedIds, new HashSet<>(lastCommittedSnapshot.ids()),
                    "Phản hồi của giao dịch cuối phải chứa đủ cả N id sản phẩm");

            List<Long> dbSaved = wishlistRepository.findActiveProductIdsByUserId(buyer.getId());
            assertEquals(n, dbSaved.size());
            assertEquals(expectedIds, new HashSet<>(dbSaved));

            MvcResult finalApi = mockMvc.perform(get("/api/wishlist/ids").with(user(buyerDetails)))
                    .andExpect(status().isOk())
                    .andReturn();
            ToggleHttpResult finalApiResult = parseToggleResult(finalApi);
            assertEquals(n, finalApiResult.count());
            assertEquals(expectedIds, new HashSet<>(finalApiResult.ids()));

            // Hai tab bấm cùng 1 sản phẩm đồng thời (lặp 3 vòng cho cả trạng thái chưa lưu lẫn đã lưu) -> không bao giờ lỗi unique key 500
            for (int round = 0; round < 3; round++) {
                if (round == 1) {
                    // Đưa duplicateTarget vào trạng thái đã lưu trước vòng 2
                    mockMvc.perform(post("/api/wishlist/toggle/" + duplicateTarget.getId())
                                    .with(user(buyerDetails))
                                    .with(csrf())
                                    .header("X-Wishlist-Owner", ownerEmail))
                            .andExpect(status().isOk())
                            .andExpect(jsonPath("$.added").value(true));
                }
                CyclicBarrier dupBarrier = new CyclicBarrier(2);
                List<Future<ToggleHttpResult>> dupFutures = List.of(
                        pool.submit(() -> {
                            dupBarrier.await(10, TimeUnit.SECONDS);
                            return parseToggleResult(mockMvc.perform(post("/api/wishlist/toggle/" + duplicateTarget.getId())
                                            .with(user(buyerDetails))
                                            .with(csrf())
                                            .header("X-Wishlist-Owner", ownerEmail))
                                    .andReturn());
                        }),
                        pool.submit(() -> {
                            dupBarrier.await(10, TimeUnit.SECONDS);
                            return parseToggleResult(mockMvc.perform(post("/api/wishlist/toggle/" + duplicateTarget.getId())
                                            .with(user(buyerDetails))
                                            .with(csrf())
                                            .header("X-Wishlist-Owner", ownerEmail))
                                    .andReturn());
                        })
                );
                ToggleHttpResult r1 = dupFutures.get(0).get(20, TimeUnit.SECONDS);
                ToggleHttpResult r2 = dupFutures.get(1).get(20, TimeUnit.SECONDS);
                assertTrue(r1.status() < 500 && r2.status() < 500,
                        "Vòng " + round + ": hai tab bấm trùng sản phẩm không được gây lỗi 500 unique key");
                assertEquals(200, r1.status());
                assertEquals(200, r2.status());
                assertTrue(r1.success() && r2.success());
                assertNotEquals(r1.added(), r2.added(),
                        "Vòng " + round + ": hai tab bấm trùng phải được tuần tự hóa thành 1 thêm và 1 bỏ");
            }
        } finally {
            pool.shutdownNow();
            cleanupUser(buyer);
        }
    }

    private record ToggleHttpResult(int status, boolean success, boolean added, int count, List<Long> ids) {}

    private ToggleHttpResult parseToggleResult(MvcResult mvcResult) throws Exception {
        int status = mvcResult.getResponse().getStatus();
        String body = mvcResult.getResponse().getContentAsString();
        Map<String, Object> map = objectMapper.readValue(body, new TypeReference<>() {});
        boolean success = Boolean.TRUE.equals(map.get("success"));
        boolean added = Boolean.TRUE.equals(map.get("added"));
        int count = map.get("count") instanceof Number num ? num.intValue() : 0;
        List<Long> ids = new ArrayList<>();
        if (map.get("ids") instanceof List<?> rawList) {
            for (Object item : rawList) {
                if (item instanceof Number num) {
                    ids.add(num.longValue());
                }
            }
        }
        return new ToggleHttpResult(status, success, added, count, ids);
    }

    /**
     * Giả lập cơ chế StandardSessionFacade của servlet container: mỗi request có đối tượng facade riêng
     * nhưng chia sẻ chung kho thuộc tính của phiên gốc (bao gồm SESSION_MUTEX_ATTRIBUTE).
     */
    private static final class DelegatingMockHttpSession extends MockHttpSession {
        private final MockHttpSession delegate;

        private DelegatingMockHttpSession(MockHttpSession delegate) {
            this.delegate = delegate;
        }

        @Override
        public String getId() {
            return delegate.getId();
        }

        @Override
        public Object getAttribute(String name) {
            return delegate.getAttribute(name);
        }

        @Override
        public Enumeration<String> getAttributeNames() {
            return delegate.getAttributeNames();
        }

        @Override
        public void setAttribute(String name, Object value) {
            delegate.setAttribute(name, value);
        }

        @Override
        public void removeAttribute(String name) {
            delegate.removeAttribute(name);
        }
    }

    private void assertButtonWishlisted(String html, Long productId, boolean expectedWishlisted) {
        Pattern btnPattern = Pattern.compile(
                "<button[^>]*data-wishlist-id=\"" + productId + "\"[^>]*>(.*?)</button>",
                Pattern.DOTALL
        );
        Matcher matcher = btnPattern.matcher(html);
        assertTrue(matcher.find(), "Không tìm thấy nút wishlist cho sản phẩm id=" + productId);
        String fullButton = matcher.group(0);
        if (expectedWishlisted) {
            assertTrue(fullButton.contains("data-wishlisted=\"true\""),
                    "Nút sản phẩm id=" + productId + " phải có data-wishlisted=\"true\": " + fullButton);
            assertTrue(fullButton.contains("is-wishlisted") && fullButton.contains("text-danger"),
                    "Nút sản phẩm id=" + productId + " phải được tô đỏ từ server: " + fullButton);
            assertTrue(fullButton.contains("fill-current"),
                    "Biểu tượng tim của sản phẩm id=" + productId + " phải có fill-current từ server: " + fullButton);
        } else {
            assertTrue(fullButton.contains("data-wishlisted=\"false\""),
                    "Nút sản phẩm id=" + productId + " phải có data-wishlisted=\"false\": " + fullButton);
            assertFalse(fullButton.contains("is-wishlisted"),
                    "Nút sản phẩm id=" + productId + " chưa lưu không được có is-wishlisted: " + fullButton);
            assertFalse(fullButton.contains("fill-current"),
                    "Biểu tượng tim của sản phẩm id=" + productId + " chưa lưu không được có fill-current: " + fullButton);
        }
    }

    private int countOccurrences(String text, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(needle, idx)) != -1) {
            count++;
            idx += needle.length();
        }
        return count;
    }
}
