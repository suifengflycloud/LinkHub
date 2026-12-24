package io.linkhub.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication(scanBasePackages = "io.linkhub")
public class LinkHubApplication {

    public static void main(String[] args) {
        SpringApplication.run(LinkHubApplication.class, args);
    }
}
