package com.canteenpay.config;

import com.canteenpay.entity.MenuItem;
import com.canteenpay.repository.MenuItemRepository;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Sample menu data for development only.
 * A later admin page will manage real canteen items.
 */
@Component
public class MenuDataSeeder implements ApplicationRunner {

    private final MenuItemRepository menuItemRepository;

    public MenuDataSeeder(MenuItemRepository menuItemRepository) {
        this.menuItemRepository = menuItemRepository;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (menuItemRepository.count() > 0) {
            return;
        }

        List<MenuItem> sampleItems = List.of(
            new MenuItem("Masala Dosa", "Crispy rice crepe stuffed with spiced potato filling and chutney.", 5000L, true),
            new MenuItem("Samosa (2 pcs)", "Warm crispy pastry filled with spiced potatoes and peas.", 3000L, true),
            new MenuItem("Veg Sandwich", "Grilled bread with cucumber, tomato, potato, and green chutney.", 4000L, true),
            new MenuItem("Cold Coffee", "Chilled blended coffee topped with light froth.", 4550L, true),
            new MenuItem("Masala Chai", "Hot Indian spiced tea brewed fresh.", 1500L, true)
        );

        menuItemRepository.saveAll(sampleItems);
    }
}
