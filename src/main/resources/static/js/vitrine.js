(function () {
    "use strict";

    // 1. Theme Toggle (Light / Dark)
    const themeToggle = document.getElementById("theme-toggle");
    if (themeToggle) {
        const syncThemeAria = () => {
            const isDark = document.documentElement.dataset.theme === "dark";
            themeToggle.setAttribute("aria-pressed", String(isDark));
        };
        syncThemeAria();

        themeToggle.addEventListener("click", () => {
            const nextTheme = document.documentElement.dataset.theme === "dark" ? "light" : "dark";
            document.documentElement.dataset.theme = nextTheme;
            try {
                localStorage.setItem("vitrine-theme", nextTheme);
            } catch (ignored) {
                // Ignore storage failures in private browsing
            }
            syncThemeAria();
        });
    }

    // 2. Graceful Image Error Fallback
    document.querySelectorAll(".offer-card__img").forEach((img) => {
        img.addEventListener("error", () => {
            img.classList.add("is-hidden");
            const placeholder = img.parentElement && img.parentElement.querySelector(".offer-card__img-placeholder");
            if (placeholder) {
                placeholder.classList.remove("is-hidden");
            }
        });
    });

    // 3. Instant Filter Chips + Search + Client Sort
    const grid = document.getElementById("offers-grid");
    const searchInput = document.getElementById("search-input");
    const sortSelect = document.getElementById("sort-select");
    const filterEmptyState = document.getElementById("filter-empty-state");
    const resetFiltersBtn = document.getElementById("reset-filters-btn");
    const visibleCountEl = document.getElementById("visible-count");
    const chips = Array.from(document.querySelectorAll(".chip[data-filter]"));

    let activeFilter = "all";

    const normalize = (value) => (value || "")
        .toLowerCase()
        .normalize("NFD")
        .replace(/[\u0300-\u036f]/g, "");

    const applyFiltersAndSort = () => {
        if (!grid) {
            return;
        }
        const cards = Array.from(grid.querySelectorAll(".offer-card"));
        const searchTerms = normalize(searchInput ? searchInput.value.trim() : "");

        let visibleCards = [];
        cards.forEach((card) => {
            const title = normalize(card.dataset.title || "");
            const isFull = card.dataset.full === "true";
            const discount = Number.parseInt(card.dataset.discount || "0", 10);

            const matchesSearch = !searchTerms || title.includes(searchTerms);
            let matchesChip = true;
            if (activeFilter === "full") {
                matchesChip = isFull;
            } else if (activeFilter === "discount-20") {
                matchesChip = discount >= 20;
            } else if (activeFilter === "discount-35") {
                matchesChip = discount >= 35;
            }

            const visible = matchesSearch && matchesChip;
            card.classList.toggle("is-hidden", !visible);
            if (visible) {
                visibleCards.push(card);
            }
        });

        const sortMode = sortSelect ? sortSelect.value : "recent";
        cards.sort((a, b) => {
            if (sortMode === "discount-desc") {
                return Number(b.dataset.discount || 0) - Number(a.dataset.discount || 0);
            }
            if (sortMode === "price-asc") {
                return Number(a.dataset.price || 0) - Number(b.dataset.price || 0);
            }
            if (sortMode === "price-desc") {
                return Number(b.dataset.price || 0) - Number(a.dataset.price || 0);
            }
            return Number(a.dataset.index || 0) - Number(b.dataset.index || 0);
        });
        cards.forEach((card) => grid.appendChild(card));

        if (visibleCountEl) {
            visibleCountEl.textContent = String(visibleCards.length);
        }
        if (filterEmptyState) {
            filterEmptyState.classList.toggle("is-hidden", visibleCards.length > 0);
        }
        grid.classList.toggle("is-hidden", visibleCards.length === 0);
    };

    chips.forEach((chip) => {
        chip.addEventListener("click", () => {
            activeFilter = chip.dataset.filter || "all";
            chips.forEach((c) => {
                const selected = c === chip;
                c.classList.toggle("is-active", selected);
                c.setAttribute("aria-pressed", String(selected));
            });
            applyFiltersAndSort();
        });
    });

    if (sortSelect) {
        sortSelect.addEventListener("change", applyFiltersAndSort);
    }

    if (searchInput && grid) {
        let debounceTimer = null;
        searchInput.addEventListener("input", () => {
            window.clearTimeout(debounceTimer);
            debounceTimer = window.setTimeout(applyFiltersAndSort, 120);
        });
    }

    if (resetFiltersBtn) {
        resetFiltersBtn.addEventListener("click", () => {
            activeFilter = "all";
            chips.forEach((c) => {
                const isAll = c.dataset.filter === "all";
                c.classList.toggle("is-active", isAll);
                c.setAttribute("aria-pressed", String(isAll));
            });
            if (searchInput) {
                searchInput.value = "";
            }
            if (sortSelect) {
                sortSelect.value = "recent";
            }
            applyFiltersAndSort();
        });
    }

    // 4. Share / Copy Offer Link + Toast
    const toastEl = document.getElementById("toast");
    let toastTimer = null;

    const showToast = (message) => {
        if (!toastEl) {
            return;
        }
        toastEl.textContent = message;
        toastEl.classList.add("is-visible");
        window.clearTimeout(toastTimer);
        toastTimer = window.setTimeout(() => {
            toastEl.classList.remove("is-visible");
        }, 2400);
    };

    document.querySelectorAll(".offer-card__share").forEach((btn) => {
        btn.addEventListener("click", async () => {
            const path = btn.dataset.shareUrl || "";
            const title = btn.dataset.shareTitle || "Oferta no Mineirinho Achados";
            const fullUrl = new URL(path, window.location.origin).toString();

            if (navigator.share) {
                try {
                    await navigator.share({ title, url: fullUrl });
                    return;
                } catch (err) {
                    if (err && err.name === "AbortError") {
                        return;
                    }
                }
            }

            try {
                await navigator.clipboard.writeText(fullUrl);
                showToast("Link da oferta copiado!");
            } catch (ignored) {
                showToast("Copie o link pela barra do navegador.");
            }
        });
    });

    // 5. Back to Top
    const backToTopBtn = document.getElementById("back-to-top");
    if (backToTopBtn) {
        const updateBackToTop = () => {
            backToTopBtn.classList.toggle("is-visible", window.scrollY > 360);
        };
        window.addEventListener("scroll", updateBackToTop, { passive: true });
        updateBackToTop();

        backToTopBtn.addEventListener("click", () => {
            window.scrollTo({ top: 0, behavior: "smooth" });
        });
    }
})();
