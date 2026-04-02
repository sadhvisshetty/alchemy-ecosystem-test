package com.example.loanprocessing;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.ComponentScan;

@SpringBootApplication
@ComponentScan(basePackages = "com.example.loanprocessing")
public class LoanProcessingApplication {
    public static void main(String[] args) {
        SpringApplication.run(LoanProcessingApplication.class, args);
    }
}