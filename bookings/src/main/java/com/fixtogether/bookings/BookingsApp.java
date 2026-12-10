package com.fixtogether.bookings;

import com.fixtogether.common.ApiSupport;
import com.fixtogether.common.SecurityConfig;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Import;

@SpringBootApplication
@Import({SecurityConfig.class, ApiSupport.class})
public class BookingsApp {
    public static void main(String[] args) {
        SpringApplication.run(BookingsApp.class, args);
    }
}
