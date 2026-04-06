package com.flashcore.auth;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * @EnableDiscoveryClient registers this service with Consul on startup.
 * The API Gateway uses Consul to resolve "auth-service" to its actual address,
 * enabling dynamic routing without hardcoded service URLs.
 */
@SpringBootApplication
@EnableDiscoveryClient
public class AuthServiceApplication {
	public static void main(String[] args) {
		SpringApplication.run(AuthServiceApplication.class, args);
	}
}