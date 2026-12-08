package com.trendswhat.hypebe;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@EnableScheduling
public class HypeBeApplication {

	public static void main(String[] args) {
		SpringApplication.run(HypeBeApplication.class, args);
	}

}
