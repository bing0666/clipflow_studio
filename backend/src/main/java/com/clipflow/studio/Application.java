package com.clipflow.studio;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * ClipFlow Studio 后端主启动类（遵循规范仅保留 @SpringBootApplication，其余配置下沉至 config 包）。
 */
@SpringBootApplication
public class Application {

    public static void main(String[] args) {
        SpringApplication.run(Application.class, args);
    }
}
