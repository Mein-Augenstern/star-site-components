package com.starsite.consumer;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * 消费方验证应用（全新工程的视角接入七组件——只依赖已发布的构件，不含任何组件内部代码）。
 *
 * @author consumer-verify
 */
@SpringBootApplication
public class ConsumerVerifyApp {

    /**
     * 入口（验证以测试形式执行，main 仅供手工启动排查）。
     *
     * @param args 启动参数
     */
    public static void main(String[] args) {
        SpringApplication.run(ConsumerVerifyApp.class, args);
    }
}
