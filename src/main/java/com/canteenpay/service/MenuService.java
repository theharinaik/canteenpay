package com.canteenpay.service;

import com.canteenpay.dto.MenuItemView;
import com.canteenpay.entity.MenuItem;
import com.canteenpay.repository.MenuItemRepository;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.Locale;

@Service
public class MenuService {

    private static final String IMG_DOSA_PHOTO = "/img/food/dosa.jpg";
    private static final String IMG_SAMOSA_PHOTO = "/img/food/samosa.jpg";
    private static final String IMG_SANDWICH_PHOTO = "/img/food/sandwich.jpg";
    private static final String IMG_COFFEE_PHOTO = "/img/food/coffee.jpg";
    private static final String IMG_CHAI_PHOTO = "/img/food/chai.jpg";
    private static final String IMG_HERO_PHOTO = "/img/hero/hero.jpg";

    private static final String IMG_DOSA_SVG = "/img/food-dosa.svg";
    private static final String IMG_SAMOSA_SVG = "/img/food-samosa.svg";
    private static final String IMG_SANDWICH_SVG = "/img/food-sandwich.svg";
    private static final String IMG_COFFEE_SVG = "/img/food-coffee.svg";
    private static final String IMG_CHAI_SVG = "/img/food-chai.svg";
    private static final String IMG_DEFAULT_SVG = "/img/food-default.svg";
    private static final String IMG_HERO_SVG = "/img/hero-canteen.svg";

    // Checked once at startup and cached: fixed constant photo path if present on classpath, else SVG fallback.
    private static final String RESOLVED_DOSA = selectExisting(IMG_DOSA_PHOTO, IMG_DOSA_SVG);
    private static final String RESOLVED_SAMOSA = selectExisting(IMG_SAMOSA_PHOTO, IMG_SAMOSA_SVG);
    private static final String RESOLVED_SANDWICH = selectExisting(IMG_SANDWICH_PHOTO, IMG_SANDWICH_SVG);
    private static final String RESOLVED_COFFEE = selectExisting(IMG_COFFEE_PHOTO, IMG_COFFEE_SVG);
    private static final String RESOLVED_CHAI = selectExisting(IMG_CHAI_PHOTO, IMG_CHAI_SVG);
    private static final String RESOLVED_HERO = selectExisting(IMG_HERO_PHOTO, IMG_HERO_SVG);

    private final MenuItemRepository menuItemRepository;

    public MenuService(MenuItemRepository menuItemRepository) {
        this.menuItemRepository = menuItemRepository;
    }

    /**
     * Returns all menu items (including unavailable ones) mapped to safe view DTOs.
     * Note: In the ordering stage, the server MUST reject orders containing unavailable items
     * and always read prices from PostgreSQL instead of trusting values from the browser.
     */
    @Transactional(readOnly = true)
    public List<MenuItemView> getMenuForDisplay() {
        return menuItemRepository.findAllByOrderByIdAsc().stream()
            .map(this::toView)
            .toList();
    }

    private MenuItemView toView(MenuItem item) {
        return new MenuItemView(
            item.getId(),
            item.getName(),
            item.getDescription(),
            formatPricePaise(item.getPricePaise()),
            item.getPricePaise(),
            item.isAvailable(),
            resolveImagePath(item.getName())
        );
    }

    /**
     * Maps a menu item name to a fixed constant classpath path (photo if present at startup, else SVG).
     * Never uses user input to construct a file path.
     */
    public static String resolveImagePath(String itemName) {
        if (itemName == null || itemName.isBlank()) {
            return IMG_DEFAULT_SVG;
        }
        String normalized = itemName.toLowerCase(Locale.ENGLISH);
        if (normalized.contains("dosa")) {
            return RESOLVED_DOSA;
        }
        if (normalized.contains("samosa")) {
            return RESOLVED_SAMOSA;
        }
        if (normalized.contains("sandwich")) {
            return RESOLVED_SANDWICH;
        }
        if (normalized.contains("coffee")) {
            return RESOLVED_COFFEE;
        }
        if (normalized.contains("chai") || normalized.contains("tea")) {
            return RESOLVED_CHAI;
        }
        return IMG_DEFAULT_SVG;
    }

    /**
     * Returns the fixed hero photo path if present on the classpath at startup, else the hero SVG.
     */
    public static String resolveHeroImagePath() {
        return RESOLVED_HERO;
    }

    /**
     * Helper for testing the photo-vs-SVG selection rule without modifying classpath files.
     */
    public static String selectImagePath(boolean photoExists, String photoPath, String svgFallbackPath) {
        return photoExists ? photoPath : svgFallbackPath;
    }

    private static String selectExisting(String photoPath, String svgFallbackPath) {
        if (photoPath.startsWith("/img/food/")) {
            String webp = photoPath.replace(".jpg", ".webp");
            if (new ClassPathResource("static" + webp).exists()) {
                return webp;
            }
        }
        boolean exists = new ClassPathResource("static" + photoPath).exists();
        return selectImagePath(exists, photoPath, svgFallbackPath);
    }

    /**
     * Single place that converts paise (long) to a rupee string for display only.
     * Uses BigDecimal.toPlainString() so the dot decimal separator never depends on OS locale.
     */
    public static String formatPricePaise(long pricePaise) {
        if (pricePaise < 0) {
            throw new IllegalArgumentException("Price in paise cannot be negative.");
        }
        return "₹" + BigDecimal.valueOf(pricePaise, 2).toPlainString();
    }
}
