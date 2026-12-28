package com.vietspecialty.service;

import com.vietspecialty.domain.entity.Product;
import com.vietspecialty.domain.entity.User;
import com.vietspecialty.domain.entity.Wishlist;
import com.vietspecialty.domain.enums.ProductStatus;
import com.vietspecialty.dto.response.ProductCardResponse;
import com.vietspecialty.mapper.ProductMapper;
import com.vietspecialty.repository.ProductRepository;
import com.vietspecialty.repository.UserRepository;
import com.vietspecialty.repository.WishlistRepository;
import com.vietspecialty.security.CustomUserDetails;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.WebUtils;

import java.util.*;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class WishlistService {

    public static final String SESSION_WISHLIST_KEY = "VS_WISHLIST_IDS";
    public static final String REQUEST_WISHLIST_CACHE_KEY = "VS_REQ_WISHLIST_IDS";

    private final ProductRepository productRepository;
    private final WishlistRepository wishlistRepository;
    private final UserRepository userRepository;
    private final TransactionTemplate readCommittedTx;

    public WishlistService(
            ProductRepository productRepository,
            WishlistRepository wishlistRepository,
            UserRepository userRepository,
            PlatformTransactionManager transactionManager
    ) {
        this.productRepository = productRepository;
        this.wishlistRepository = wishlistRepository;
        this.userRepository = userRepository;
        TransactionTemplate tx = new TransactionTemplate(transactionManager);
        tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
        tx.setIsolationLevel(TransactionDefinition.ISOLATION_READ_COMMITTED);
        this.readCommittedTx = tx;
    }

    /**
     * Gộp danh sách yêu thích của khách vãng lai trong session vào CSDL khi đăng nhập,
     * khóa dòng user trước khi đọc và khóa session bằng mutex để không mất mục khi có truy cập song song.
     */
    public void mergeGuestSessionWishlistOnLogin(Long userId, HttpSession session) {
        if (userId == null || session == null) {
            return;
        }
        if (!hasGuestSessionItems(session)) {
            clearSessionWishlistUnderMutex(session);
            return;
        }
        readCommittedTx.executeWithoutResult(status -> {
            Optional<User> lockedUser = userRepository.findByIdForUpdate(userId);
            if (lockedUser.isEmpty()) {
                return;
            }
            mergeLockedUserWithSession(lockedUser.get(), session);
        });
    }

    public Set<Long> getWishlistIds(CustomUserDetails userDetails, HttpSession session) {
        if (userDetails != null) {
            Long userId = userDetails.getId();
            if (hasGuestSessionItems(session)) {
                mergeGuestSessionWishlistOnLogin(userId, session);
            }
            List<Long> dbIds = readCommittedTx.execute(
                    status -> wishlistRepository.findActiveProductIdsByUserId(userId)
            );
            return Collections.unmodifiableSet(new LinkedHashSet<>(dbIds != null ? dbIds : List.of()));
        }

        Set<Long> rawSessionIds = readSessionWishlistUnderMutex(session);
        if (rawSessionIds.isEmpty()) {
            return Set.of();
        }
        List<Long> activeIds = readCommittedTx.execute(
                status -> productRepository.findActiveIdsByIdIn(rawSessionIds)
        );
        Set<Long> activeSet = activeIds != null ? new HashSet<>(activeIds) : Set.of();
        Set<Long> filtered = rawSessionIds.stream()
                .filter(activeSet::contains)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        return Collections.unmodifiableSet(filtered);
    }

    @SuppressWarnings("unchecked")
    public Set<Long> getRequestCachedWishlistIds(HttpServletRequest request, CustomUserDetails userDetails) {
        if (request != null) {
            Object cached = request.getAttribute(REQUEST_WISHLIST_CACHE_KEY);
            if (cached instanceof Set<?> set) {
                return (Set<Long>) set;
            }
        }
        CustomUserDetails resolvedUser = userDetails != null ? userDetails : resolveCurrentUser();
        HttpSession session = request != null ? request.getSession(false) : null;
        Set<Long> ids = getWishlistIds(resolvedUser, session);
        if (request != null) {
            request.setAttribute(REQUEST_WISHLIST_CACHE_KEY, ids);
        }
        return ids;
    }

    public void applyModelAttributes(BiConsumer<String, Object> sink, HttpServletRequest request, CustomUserDetails userDetails) {
        Set<Long> ids = getRequestCachedWishlistIds(request, userDetails);
        sink.accept("wishlistIds", ids);
        sink.accept("serverWishlistCount", ids.size());
        sink.accept("serverWishlistIdsCsv", ids.stream().map(String::valueOf).collect(Collectors.joining(",")));
    }

    public Map<String, Object> toggleWishlist(
            Long productId,
            CustomUserDetails userDetails,
            HttpSession session,
            HttpServletRequest request
    ) {
        if (userDetails != null) {
            return toggleSignedInWishlist(productId, userDetails.getId(), session, request);
        }
        return toggleGuestWishlist(productId, session, request);
    }

    private Map<String, Object> toggleSignedInWishlist(
            Long productId,
            Long userId,
            HttpSession session,
            HttpServletRequest request
    ) {
        boolean outerTxActive = TransactionSynchronizationManager.isActualTransactionActive();
        int maxAttempts = outerTxActive ? 1 : 2;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                Map<String, Object> res = readCommittedTx.execute(status -> {
                    // Khóa dòng user TRƯỚC mọi câu SELECT thường để tuần tự hóa theo người dùng và đọc snapshot mới nhất sau commit khác
                    Optional<User> lockedUser = userRepository.findByIdForUpdate(userId);
                    if (lockedUser.isEmpty()) {
                        return Map.of("success", false, "message", "Tài khoản không tồn tại");
                    }

                    if (hasGuestSessionItems(session)) {
                        mergeLockedUserWithSession(lockedUser.get(), session);
                    }

                    boolean added;
                    if (wishlistRepository.existsByUserIdAndProductId(userId, productId)) {
                        wishlistRepository.deleteByUserIdAndProductId(userId, productId);
                        wishlistRepository.flush();
                        added = false;
                    } else {
                        if (!productRepository.existsByIdAndStatus(productId, ProductStatus.ACTIVE)) {
                            return Map.of("success", false, "message", "Sản phẩm không tồn tại");
                        }
                        wishlistRepository.saveAndFlush(Wishlist.builder()
                                .user(lockedUser.get())
                                .product(productRepository.getReferenceById(productId))
                                .build());
                        added = true;
                    }

                    Set<Long> snapshot = Collections.unmodifiableSet(
                            new LinkedHashSet<>(wishlistRepository.findActiveProductIdsByUserId(userId))
                    );
                    if (request != null) {
                        request.setAttribute(REQUEST_WISHLIST_CACHE_KEY, snapshot);
                    }
                    return buildToggleSuccessResponse(added, snapshot);
                });
                return res != null ? res : Map.of("success", false, "message", "Không thể cập nhật danh sách yêu thích");
            } catch (DataIntegrityViolationException | PessimisticLockingFailureException ex) {
                if (attempt >= maxAttempts) {
                    throw ex;
                }
            }
        }
        return Map.of("success", false, "message", "Không thể cập nhật danh sách yêu thích");
    }

    private Map<String, Object> toggleGuestWishlist(
            Long productId,
            HttpSession session,
            HttpServletRequest request
    ) {
        HttpSession targetSession = session != null ? session : (request != null ? request.getSession(true) : null);
        Object mutex = targetSession != null ? WebUtils.getSessionMutex(targetSession) : this;

        boolean added;
        Set<Long> snapshot;
        synchronized (mutex) {
            Set<Long> sessionIds = new LinkedHashSet<>(peekSessionWishlistIdsUnsafe(targetSession));
            if (sessionIds.contains(productId)) {
                sessionIds.remove(productId);
                added = false;
            } else {
                boolean activeExists = Boolean.TRUE.equals(readCommittedTx.execute(
                        status -> productRepository.existsByIdAndStatus(productId, ProductStatus.ACTIVE)
                ));
                if (!activeExists) {
                    return Map.of("success", false, "message", "Sản phẩm không tồn tại");
                }
                sessionIds.add(productId);
                added = true;
            }
            if (!sessionIds.isEmpty()) {
                Set<Long> toCheck = new LinkedHashSet<>(sessionIds);
                List<Long> activeIds = readCommittedTx.execute(
                        status -> productRepository.findActiveIdsByIdIn(toCheck)
                );
                Set<Long> activeSet = activeIds != null ? new HashSet<>(activeIds) : Set.of();
                sessionIds.retainAll(activeSet);
            }
            if (targetSession != null) {
                if (sessionIds.isEmpty()) {
                    targetSession.removeAttribute(SESSION_WISHLIST_KEY);
                } else {
                    targetSession.setAttribute(SESSION_WISHLIST_KEY, new LinkedHashSet<>(sessionIds));
                }
            }
            snapshot = Collections.unmodifiableSet(new LinkedHashSet<>(sessionIds));
        }

        if (request != null) {
            request.setAttribute(REQUEST_WISHLIST_CACHE_KEY, snapshot);
        }
        return buildToggleSuccessResponse(added, snapshot);
    }

    public void clearWishlist(CustomUserDetails userDetails, HttpSession session, HttpServletRequest request) {
        if (userDetails != null) {
            Long userId = userDetails.getId();
            readCommittedTx.executeWithoutResult(status -> {
                userRepository.findByIdForUpdate(userId);
                wishlistRepository.deleteAllByUserId(userId);
                wishlistRepository.flush();
            });
        }
        clearSessionWishlistUnderMutex(session);
        if (request != null) {
            request.setAttribute(REQUEST_WISHLIST_CACHE_KEY, Set.of());
        }
    }

    @Transactional(readOnly = true)
    public List<ProductCardResponse> getWishlistProducts(Set<Long> ids) {
        if (ids == null || ids.isEmpty()) {
            return List.of();
        }
        List<Product> products = productRepository.findActiveWithDetailsByIds(ids);
        Map<Long, Product> byId = products.stream()
                .collect(Collectors.toMap(Product::getId, Function.identity(), (a, b) -> a));
        return ids.stream()
                .map(byId::get)
                .filter(Objects::nonNull)
                .map(ProductMapper::toCardResponse)
                .collect(Collectors.toList());
    }

    private void mergeLockedUserWithSession(User lockedUser, HttpSession session) {
        if (session == null || lockedUser == null) {
            return;
        }
        Object mutex = WebUtils.getSessionMutex(session);
        Set<Long> sessionIds;
        synchronized (mutex) {
            sessionIds = peekSessionWishlistIdsUnsafe(session);
            if (sessionIds.isEmpty()) {
                session.removeAttribute(SESSION_WISHLIST_KEY);
                return;
            }
        }

        Long userId = lockedUser.getId();
        Set<Long> existingIds = new HashSet<>(wishlistRepository.findProductIdsByUserId(userId));
        Set<Long> candidateIds = sessionIds.stream()
                .filter(Objects::nonNull)
                .filter(id -> !existingIds.contains(id))
                .collect(Collectors.toCollection(LinkedHashSet::new));

        if (!candidateIds.isEmpty()) {
            Set<Long> activeIds = new HashSet<>(productRepository.findActiveIdsByIdIn(candidateIds));
            List<Wishlist> toSave = candidateIds.stream()
                    .filter(activeIds::contains)
                    .map(pid -> Wishlist.builder()
                            .user(lockedUser)
                            .product(productRepository.getReferenceById(pid))
                            .build())
                    .toList();
            if (!toSave.isEmpty()) {
                wishlistRepository.saveAllAndFlush(toSave);
            }
        }

        synchronized (mutex) {
            Set<Long> current = peekSessionWishlistIdsUnsafe(session);
            if (current.isEmpty() || sessionIds.containsAll(current)) {
                session.removeAttribute(SESSION_WISHLIST_KEY);
            } else {
                Set<Long> remaining = new LinkedHashSet<>(current);
                remaining.removeAll(sessionIds);
                session.setAttribute(SESSION_WISHLIST_KEY, remaining);
            }
        }
    }

    private Map<String, Object> buildToggleSuccessResponse(boolean added, Set<Long> snapshot) {
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("success", true);
        res.put("added", added);
        res.put("count", snapshot.size());
        res.put("ids", new ArrayList<>(snapshot));
        res.put("message", added ? "Đã thêm đặc sản vào danh sách yêu thích" : "Đã bỏ khỏi danh sách yêu thích");
        return res;
    }

    private boolean hasGuestSessionItems(HttpSession session) {
        if (session == null) {
            return false;
        }
        synchronized (WebUtils.getSessionMutex(session)) {
            Object raw = session.getAttribute(SESSION_WISHLIST_KEY);
            return raw instanceof Collection<?> col && !col.isEmpty();
        }
    }

    private Set<Long> readSessionWishlistUnderMutex(HttpSession session) {
        if (session == null) {
            return Set.of();
        }
        synchronized (WebUtils.getSessionMutex(session)) {
            return peekSessionWishlistIdsUnsafe(session);
        }
    }

    private void clearSessionWishlistUnderMutex(HttpSession session) {
        if (session == null) {
            return;
        }
        synchronized (WebUtils.getSessionMutex(session)) {
            session.removeAttribute(SESSION_WISHLIST_KEY);
        }
    }

    private Set<Long> peekSessionWishlistIdsUnsafe(HttpSession session) {
        if (session == null) {
            return Set.of();
        }
        Object raw = session.getAttribute(SESSION_WISHLIST_KEY);
        if (raw instanceof Collection<?> col && !col.isEmpty()) {
            Set<Long> copy = new LinkedHashSet<>();
            for (Object item : col) {
                if (item instanceof Number n) {
                    copy.add(n.longValue());
                }
            }
            return copy;
        }
        return Set.of();
    }

    private CustomUserDetails resolveCurrentUser() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof CustomUserDetails details) {
            return details;
        }
        return null;
    }
}
