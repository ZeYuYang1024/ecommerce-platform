package com.ecommerce.member.checkout;

import org.springframework.context.annotation.*;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

@Configuration
@Conditional(CheckoutGuard.Serving.class)
class ScanConfiguration {
    @Bean
    ThreadPoolTaskScheduler memberRefundScheduler() {
        var scheduler=new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("member-refund-");
        return scheduler;
    }

    @Bean
    @Primary
    ThreadPoolTaskScheduler taskScheduler() {
        var scheduler=new ThreadPoolTaskScheduler();
        scheduler.setPoolSize(3);
        return scheduler;
    }
}
