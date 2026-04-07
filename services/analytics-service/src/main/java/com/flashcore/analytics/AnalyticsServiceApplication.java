// AnalyticsServiceApplication.java
package com.flashcore.analytics;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
// @EnableScheduling is required for @Scheduled on DigestScheduler.
// Without it, Spring never starts the scheduled task executor and
// all @Scheduled methods silently become no-ops with no error at startup.
public class AnalyticsServiceApplication {

	public static void main(String[] args) {
		SpringApplication.run(AnalyticsServiceApplication.class, args);
	}
}