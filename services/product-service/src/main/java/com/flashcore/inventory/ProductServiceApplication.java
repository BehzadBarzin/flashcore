package com.flashcore.inventory;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cache.annotation.EnableCaching;
import org.springframework.scheduling.annotation.EnableAsync;

@SpringBootApplication
@EnableCaching   // activates Spring's cache proxy infrastructure; without this,
// @Cacheable/@CacheEvict annotations are silently ignored
@EnableAsync     // enables @Async method execution on a separate thread pool
public class ProductServiceApplication {

	public static void main(String[] args) {
		SpringApplication.run(ProductServiceApplication.class, args);
	}
}