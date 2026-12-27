package com.canteenpay;

import com.canteenpay.config.MenuDataSeeder;
import com.canteenpay.dto.MenuItemView;
import com.canteenpay.entity.MenuItem;
import com.canteenpay.repository.MenuItemRepository;
import com.canteenpay.service.MenuService;
import jakarta.validation.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.DefaultApplicationArguments;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.List;
import java.util.Locale;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.redirectedUrlPattern;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
class MenuIntegrationTests {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private MenuItemRepository menuItemRepository;

    @Autowired
    private MenuDataSeeder menuDataSeeder;

    @Test
    void menuRedirectsToLoginWhenLoggedOut() throws Exception {
        mockMvc.perform(get("/menu"))
            .andExpect(status().is3xxRedirection())
            .andExpect(redirectedUrlPattern("**/login"));
    }

    @Test
    @WithMockUser(username = "student@college.edu", roles = "USER")
    void loggedInUserSeesMenuViewDtosWithRupeePrices() throws Exception {
        // Running seeder again must NOT duplicate items
        menuDataSeeder.run(new DefaultApplicationArguments());
        assertThat(menuItemRepository.count()).isEqualTo(5);

        MvcResult result = mockMvc.perform(get("/menu"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("Masala Dosa")))
            .andExpect(content().string(containsString("₹50.00")))
            .andExpect(content().string(containsString("Cold Coffee")))
            .andExpect(content().string(containsString("₹45.50")))
            .andExpect(content().string(containsString("Masala Chai")))
            .andExpect(content().string(containsString("₹15.00")))
            .andReturn();

        // Confirm template receives MenuItemView DTOs, never the MenuItem entity
        Object modelItems = result.getModelAndView().getModel().get("menuItems");
        assertThat(modelItems).isInstanceOf(List.class);
        List<?> items = (List<?>) modelItems;
        assertThat(items).hasSize(5);
        assertThat(items).allMatch(item -> item instanceof MenuItemView);
    }

    @Test
    @WithMockUser(username = "student@college.edu", roles = "USER")
    void homePageLinksToMenuWhenLoggedIn() throws Exception {
        mockMvc.perform(get("/"))
            .andExpect(status().isOk())
            .andExpect(content().string(containsString("href=\"/menu\"")));
    }

    @Test
    void formatsPaiseToRupeesIndependentOfLocale() {
        Locale originalLocale = Locale.getDefault();
        try {
            // German locale normally uses ',' as the decimal separator
            Locale.setDefault(Locale.GERMANY);

            assertThat(MenuService.formatPricePaise(5L)).isEqualTo("₹0.05");
            assertThat(MenuService.formatPricePaise(100L)).isEqualTo("₹1.00");
            assertThat(MenuService.formatPricePaise(4550L)).isEqualTo("₹45.50");
        } finally {
            Locale.setDefault(originalLocale);
        }
    }

    @Test
    void duplicateMenuItemNameIsRejected() {
        MenuItem duplicate = new MenuItem("Masala Dosa", "Duplicate dish", 6000L, true);
        assertThatThrownBy(() -> menuItemRepository.saveAndFlush(duplicate))
            .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void priceBelow100PaiseIsRejected() {
        MenuItem tooCheap = new MenuItem("Tiny Candy", "Below Razorpay minimum", 50L, true);
        assertThatThrownBy(() -> menuItemRepository.saveAndFlush(tooCheap))
            .isInstanceOfAny(ConstraintViolationException.class, DataIntegrityViolationException.class);
    }

    @Test
    @WithMockUser(username = "student@college.edu", roles = "USER")
    void unavailableItemShowsUnavailableBadgeAndEscapesHtml() throws Exception {
        MenuItem unavailableItem = menuItemRepository.saveAndFlush(
            new MenuItem("Paneer Roll", "<b>Sold out</b> for today", 7000L, false)
        );
        try {
            mockMvc.perform(get("/menu"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Paneer Roll")))
                .andExpect(content().string(containsString("₹70.00")))
                .andExpect(content().string(containsString("Unavailable")))
                .andExpect(content().string(not(containsString("<b>Sold out</b>"))))
                .andExpect(content().string(containsString("&lt;b&gt;Sold out&lt;/b&gt;")));
        } finally {
            menuItemRepository.delete(unavailableItem);
        }
    }
}
