package io.linkhub.server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.mongo.MongoAutoConfiguration;

@SpringBootApplication(
        scanBasePackages = "io.linkhub",
        exclude = {MongoAutoConfiguration.class}
)
public class LinkHubApplication {

    public static void main(String[] args) {
        SpringApplication.run(LinkHubApplication.class, args);
    }
}
