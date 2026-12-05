package com.victim.config;

import com.victim.entity.OrderEntity;
import com.victim.entity.Product;
import com.victim.repo.OrderRepository;
import com.victim.repo.ProductRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

@Component
public class DataSeeder implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DataSeeder.class);
    private static final int PRODUCT_COUNT = 5_000;
    private static final int ORDER_COUNT = 50_000;
    private static final int BATCH_SIZE = 1_000;

    private final ProductRepository productRepository;
    private final OrderRepository orderRepository;

    public DataSeeder(ProductRepository productRepository, OrderRepository orderRepository) {
        this.productRepository = productRepository;
        this.orderRepository = orderRepository;
    }

    @Override
    public void run(String... args) {
        long start = System.currentTimeMillis();

        if (productRepository.count() == 0) {
            List<Product> batch = new ArrayList<>(BATCH_SIZE);
            for (int i = 1; i <= PRODUCT_COUNT; i++) {
                batch.add(new Product(
                        "Product " + i,
                        "Category-" + (i % 20),
                        "Sample catalog item #" + i + " seeded for unpaginated response load testing.",
                        BigDecimal.valueOf(10.0 + (i % 100)),
                        100 + (i % 50)
                ));
                if (batch.size() == BATCH_SIZE) {
                    productRepository.saveAll(batch);
                    batch.clear();
                }
            }
            if (!batch.isEmpty()) {
                productRepository.saveAll(batch);
            }
        }

        if (orderRepository.count() == 0) {
            List<OrderEntity> batch = new ArrayList<>(BATCH_SIZE);
            Instant now = Instant.now();
            for (int i = 1; i <= ORDER_COUNT; i++) {
                long userId = (i % 500) + 1L;
                long productId = (i % PRODUCT_COUNT) + 1L;
                int qty = (i % 5) + 1;
                batch.add(new OrderEntity(
                        userId,
                        productId,
                        qty,
                        BigDecimal.valueOf(15.0 * qty),
                        "COMPLETED",
                        now.minusSeconds(i)
                ));
                if (batch.size() == BATCH_SIZE) {
                    orderRepository.saveAll(batch);
                    batch.clear();
                }
            }
            if (!batch.isEmpty()) {
                orderRepository.saveAll(batch);
            }
        }

        log.info("DataSeeder complete in {} ms: {} products, {} orders",
                System.currentTimeMillis() - start,
                productRepository.count(),
                orderRepository.count());
    }
}
