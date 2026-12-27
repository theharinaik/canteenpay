package com.canteenpay;

import com.canteenpay.config.RazorpayProperties;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication
@EnableConfigurationProperties(RazorpayProperties.class)
public class CanteenPayApplication {

    public static void main(String[] args) {
        SpringApplication.run(CanteenPayApplication.class, args);
    }
}
