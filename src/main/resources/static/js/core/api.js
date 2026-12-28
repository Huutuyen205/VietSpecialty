/**
 * VietSpecialty - Core API Client Wrapper
 * Tự động gắn CSRF token, xử lý phân quyền và thông báo lỗi tập trung.
 */
const api = {
    getCsrfToken() {
        const meta = document.querySelector('meta[name="_csrf"]');
        return meta ? meta.getAttribute('content') : '';
    },

    getCsrfHeader() {
        const meta = document.querySelector('meta[name="_csrf_header"]');
        return meta ? meta.getAttribute('content') : 'X-CSRF-TOKEN';
    },

    async request(url, options = {}) {
        const headers = {
            'Content-Type': 'application/json',
            'Accept': 'application/json',
            ...(options.headers || {})
        };

        // Gắn CSRF Token cho các phương thức ghi (POST, PUT, PATCH, DELETE)
        const method = (options.method || 'GET').toUpperCase();
        if (['POST', 'PUT', 'PATCH', 'DELETE'].includes(method)) {
            const token = this.getCsrfToken();
            const headerName = this.getCsrfHeader();
            if (token && headerName) {
                headers[headerName] = token;
            }
        }

        try {
            const response = await fetch(url, { ...options, headers });

            // 401: Chưa đăng nhập -> Chuyển hướng sang trang đăng nhập
            if (response.status === 401) {
                window.location.href = '/login?redirect=' + encodeURIComponent(window.location.pathname + window.location.search);
                return null;
            }

            // 403: Không có quyền truy cập
            if (response.status === 403) {
                if (window.toast) {
                    window.toast.error('Bạn không có quyền thực hiện thao tác này');
                }
                throw new Error('Access Denied');
            }

            const contentType = response.headers.get('content-type') || '';
            if (!contentType.includes('application/json')) {
                if (response.redirected || response.status === 403) {
                    throw { status: response.status, message: 'Phiên đăng nhập đã hết hạn hoặc không có quyền truy cập' };
                }
                throw { status: response.status, message: 'Máy chủ trả về phản hồi không hợp lệ (' + response.status + ')' };
            }

            const data = await response.json();

            if (!response.ok || !data.success) {
                const message = data.message || 'Yêu cầu không thể hoàn thành';
                throw { status: response.status, message, errors: data.errors, raw: data };
            }

            return data;
        } catch (error) {
            console.error('API Error:', error);
            throw error;
        }
    },

    get(url, options = {}) {
        return this.request(url, { ...options, method: 'GET' });
    },

    post(url, body = {}, options = {}) {
        return this.request(url, {
            ...options,
            method: 'POST',
            body: JSON.stringify(body)
        });
    },

    put(url, body = {}, options = {}) {
        return this.request(url, {
            ...options,
            method: 'PUT',
            body: JSON.stringify(body)
        });
    },

    patch(url, body = {}, options = {}) {
        return this.request(url, {
            ...options,
            method: 'PATCH',
            body: JSON.stringify(body)
        });
    },

    delete(url, options = {}) {
        return this.request(url, { ...options, method: 'DELETE' });
    }
};

window.api = api;

/**
 * Thao tác thêm nhanh vào giỏ hàng dùng chung toàn sàn
 */
window.quickAddToCart = async function(productId, quantity = 1) {
    if (!productId) return;
    try {
        const response = await api.post('/api/cart/items', {
            productId: Number(productId),
            quantity: quantity
        });
        if (response && response.success) {
            if (window.toast) {
                window.toast.success(response.message || 'Đã thêm đặc sản vào giỏ hàng!');
            }
            window.dispatchEvent(new CustomEvent('cart-updated'));
        }
    } catch (err) {
        if (err && err.status === 401) {
            return;
        }
        if (window.toast) {
            window.toast.error(err.message || 'Không thể thêm sản phẩm vào giỏ hàng');
        }
    }
};

window.refreshCartBadge = function() {
    window.dispatchEvent(new CustomEvent('cart-updated'));
};

/**
 * Danh sách Yêu thích (Wishlist): máy chủ là nguồn dữ liệu duy nhất.
 * Trạng thái ban đầu đọc từ thuộc tính server render trên <header>, cập nhật hoàn toàn theo phản hồi từ máy chủ.
 */
(function() {
    const wishlistState = {
        initialized: false,
        ids: new Set(),
        pendingIds: new Set(),
        toggleQueue: Promise.resolve()
    };

    function getHeaderElement() {
        return document.querySelector('header[data-wl-owner]') || document.querySelector('header[data-wishlist-ids]');
    }

    function parseCsvIds(csv) {
        const parsed = new Set();
        if (!csv) return parsed;
        String(csv).split(',').forEach(part => {
            const num = Number(part.trim());
            if (Number.isInteger(num) && num > 0) {
                parsed.add(num);
            }
        });
        return parsed;
    }

    function ensureInitialized() {
        if (wishlistState.initialized) {
            return wishlistState.ids;
        }
        const headerEl = getHeaderElement();
        if (headerEl) {
            wishlistState.ids = parseCsvIds(headerEl.getAttribute('data-wishlist-ids') || '');
            wishlistState.initialized = true;
        }
        return wishlistState.ids;
    }

    function updateHeaderAttributes(idsSet, count) {
        const headerEl = getHeaderElement();
        if (!headerEl) return;
        const csv = Array.from(idsSet).join(',');
        headerEl.setAttribute('data-wishlist-ids', csv);
        headerEl.setAttribute('data-wishlist-count', String(count));
    }

    function applyHeartState(btn, isFav) {
        if (!btn) return;
        btn.setAttribute('data-wishlisted', isFav ? 'true' : 'false');
        btn.setAttribute('aria-pressed', isFav ? 'true' : 'false');
        if (isFav) {
            btn.classList.add('text-danger', 'border-danger/40', 'is-wishlisted');
            btn.classList.remove('text-ink-muted');
        } else {
            btn.classList.remove('text-danger', 'border-danger/40', 'is-wishlisted');
            btn.classList.add('text-ink-muted');
        }
        btn.querySelectorAll('svg, [data-lucide="heart"]').forEach(icon => {
            if (isFav) {
                icon.classList.add('fill-current');
            } else {
                icon.classList.remove('fill-current');
            }
        });
    }

    window.isProductWishlisted = function(productId) {
        const id = Number(productId);
        if (!Number.isInteger(id) || id <= 0) return false;
        return ensureInitialized().has(id);
    };

    window.syncWishlistButtons = function(root) {
        const idsSet = ensureInitialized();
        const scope = (root && typeof root.querySelectorAll === 'function') ? root : document;
        scope.querySelectorAll('[data-wishlist-id]').forEach(btn => {
            const pid = Number(btn.getAttribute('data-wishlist-id'));
            if (Number.isInteger(pid) && pid > 0) {
                applyHeartState(btn, idsSet.has(pid));
            }
        });
    };

    window.toggleWishlistItem = function(productId, btnEl) {
        const id = Number(productId);
        if (!Number.isInteger(id) || id <= 0) return Promise.resolve();
        if (wishlistState.pendingIds.has(id)) return Promise.resolve();

        ensureInitialized();
        wishlistState.pendingIds.add(id);
        if (btnEl) {
            btnEl.setAttribute('aria-busy', 'true');
        }

        const runToggle = async () => {
            try {
                const headers = { 'Accept': 'application/json' };
                const token = api.getCsrfToken();
                const headerName = api.getCsrfHeader();
                if (token && headerName) {
                    headers[headerName] = token;
                }
                const headerEl = getHeaderElement();
                const owner = headerEl ? (headerEl.getAttribute('data-wl-owner') || '') : '';
                if (owner) {
                    headers['X-Wishlist-Owner'] = owner;
                }

                const response = await fetch('/api/wishlist/toggle/' + encodeURIComponent(id), {
                    method: 'POST',
                    credentials: 'same-origin',
                    headers
                });

                if (response.redirected) {
                    if (window.toast) {
                        window.toast.error('Phiên đăng nhập đã hết hạn, vui lòng tải lại trang hoặc đăng nhập lại.');
                    }
                    return;
                }

                const contentType = response.headers.get('content-type') || '';
                let data = null;
                if (contentType.includes('application/json')) {
                    try {
                        data = await response.json();
                    } catch (e) {
                        data = null;
                    }
                }

                if (response.status === 401) {
                    if (window.toast) {
                        window.toast.error((data && data.message) || 'Phiên đăng nhập đã hết hạn, vui lòng tải lại trang hoặc đăng nhập lại.');
                    }
                    return;
                }

                if (response.status === 403) {
                    if (window.toast) {
                        window.toast.error((data && data.message) || 'Phiên làm việc đã hết hạn hoặc không hợp lệ. Vui lòng tải lại trang.');
                    }
                    return;
                }

                if (!response.ok || !data || data.success !== true) {
                    if (window.toast) {
                        window.toast.error((data && data.message) || 'Không thể cập nhật danh sách yêu thích. Vui lòng thử lại.');
                    }
                    return;
                }

                if (Array.isArray(data.ids)) {
                    const nextSet = new Set();
                    data.ids.forEach(raw => {
                        const n = Number(raw);
                        if (Number.isInteger(n) && n > 0) nextSet.add(n);
                    });
                    wishlistState.ids = nextSet;
                } else if (data.added) {
                    wishlistState.ids.add(id);
                } else {
                    wishlistState.ids.delete(id);
                }
                wishlistState.initialized = true;

                const count = (typeof data.count === 'number' && data.count >= 0) ? data.count : wishlistState.ids.size;
                updateHeaderAttributes(wishlistState.ids, count);
                window.syncWishlistButtons();
                window.dispatchEvent(new CustomEvent('wishlist-updated', {
                    detail: {
                        count,
                        added: Boolean(data.added),
                        productId: id,
                        ids: Array.from(wishlistState.ids)
                    }
                }));

                if (window.toast) {
                    const msg = data.message || (data.added
                        ? 'Đã thêm đặc sản vào danh sách yêu thích'
                        : 'Đã bỏ khỏi danh sách yêu thích');
                    window.toast.success(msg);
                }
            } catch (err) {
                if (window.toast) {
                    window.toast.error('Không thể kết nối máy chủ. Vui lòng kiểm tra mạng và thử lại.');
                }
            } finally {
                wishlistState.pendingIds.delete(id);
                if (btnEl) {
                    btnEl.removeAttribute('aria-busy');
                }
            }
        };

        const next = wishlistState.toggleQueue.then(runToggle, runToggle);
        wishlistState.toggleQueue = next.catch(() => {});
        return next;
    };

    async function refreshWishlistFromServer() {
        try {
            const response = await fetch('/api/wishlist/ids', {
                method: 'GET',
                credentials: 'same-origin',
                headers: { 'Accept': 'application/json' }
            });
            if (!response.ok || response.redirected) return;
            const data = await response.json();
            if (!data || data.success !== true || !Array.isArray(data.ids)) return;

            const nextSet = new Set();
            data.ids.forEach(raw => {
                const n = Number(raw);
                if (Number.isInteger(n) && n > 0) nextSet.add(n);
            });
            wishlistState.ids = nextSet;
            wishlistState.initialized = true;

            const count = (typeof data.count === 'number' && data.count >= 0) ? data.count : nextSet.size;
            updateHeaderAttributes(nextSet, count);
            window.syncWishlistButtons();
            window.dispatchEvent(new CustomEvent('wishlist-updated', {
                detail: { count, ids: Array.from(nextSet) }
            }));
        } catch (e) {
            // Giữ nguyên trạng thái hiện tại nếu ngoại tuyến khi quay lại từ bộ nhớ đệm
        }
    }

    document.addEventListener('DOMContentLoaded', () => {
        ensureInitialized();
        window.syncWishlistButtons();

        if (document.body && typeof MutationObserver !== 'undefined') {
            let syncScheduled = false;
            const observer = new MutationObserver((mutations) => {
                let hasWishlistButton = false;
                for (const m of mutations) {
                    if (m.type !== 'childList' || !m.addedNodes) continue;
                    for (const node of m.addedNodes) {
                        if (!node || node.nodeType !== 1) continue;
                        if (node.hasAttribute('data-wishlist-id') || node.querySelector('[data-wishlist-id]')) {
                            hasWishlistButton = true;
                            break;
                        }
                    }
                    if (hasWishlistButton) break;
                }
                if (hasWishlistButton && !syncScheduled) {
                    syncScheduled = true;
                    window.requestAnimationFrame(() => {
                        syncScheduled = false;
                        window.syncWishlistButtons();
                    });
                }
            });
            observer.observe(document.body, { childList: true, subtree: true });
        }
    });

    window.addEventListener('pageshow', (event) => {
        if (event && event.persisted) {
            refreshWishlistFromServer();
        }
    });
})();
