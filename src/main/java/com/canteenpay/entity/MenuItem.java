package com.canteenpay.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.hibernate.annotations.Check;

@Entity
@Table(
    name = "menu_items",
    uniqueConstraints = @UniqueConstraint(name = "uk_menu_items_name", columnNames = "name")
)
@Check(constraints = "price_paise >= 100")
public class MenuItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @NotBlank(message = "Menu item name is required.")
    @Size(max = 100, message = "Menu item name must be 100 characters or fewer.")
    @Column(nullable = false, length = 100)
    private String name;

    @Size(max = 300, message = "Description must be 300 characters or fewer.")
    @Column(length = 300)
    private String description;

    // Stored as whole paise (long) — e.g. 3000 means ₹30.00. Razorpay minimum is 100 paise (₹1.00).
    @Min(value = 100, message = "Price must be at least 100 paise (₹1.00).")
    @Column(name = "price_paise", nullable = false)
    private long pricePaise;

    @Column(nullable = false)
    private boolean available = true;

    protected MenuItem() {
        // Required by JPA
    }

    public MenuItem(String name, String description, long pricePaise, boolean available) {
        this.name = name;
        this.description = description;
        this.pricePaise = pricePaise;
        this.available = available;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public String getDescription() {
        return description;
    }

    public long getPricePaise() {
        return pricePaise;
    }

    public boolean isAvailable() {
        return available;
    }

    // equals/hashCode based on id only using instanceof and getters so Hibernate proxies compare accurately.
    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof MenuItem other)) {
            return false;
        }
        Long thisId = this.getId();
        return thisId != null && thisId.equals(other.getId());
    }

    @Override
    public int hashCode() {
        return MenuItem.class.hashCode();
    }
}
