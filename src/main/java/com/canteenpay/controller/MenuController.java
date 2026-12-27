package com.canteenpay.controller;

import com.canteenpay.service.MenuService;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;

@Controller
public class MenuController {

    private final MenuService menuService;

    public MenuController(MenuService menuService) {
        this.menuService = menuService;
    }

    @GetMapping("/menu")
    public String menuPage(Model model) {
        model.addAttribute("menuItems", menuService.getMenuForDisplay());
        return "menu";
    }
}
