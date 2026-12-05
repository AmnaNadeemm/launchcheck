package com.victim.controller;

import com.victim.entity.OrderEntity;
import com.victim.repo.OrderRepository;
import com.victim.repo.ProductRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

@RestController
@RequestMapping("/checkout")
public class CheckoutController {

    private final ProductRepository productRepository;
    private final OrderRepository orderRepository;

    public CheckoutController(ProductRepository productRepository, OrderRepository orderRepository) {
        this.productRepository = productRepository;
        this.orderRepository = orderRepository;
    }

    /**
     * Critical flow: acquires a DB connection inside a transaction and sleeps ~50 ms,
     * quickly exhausting the tiny connection pool (size 3) under concurrency.
     */
    @PostMapping
    @Transactional
    public Map<String, Object> checkout(@RequestBody(required = false) CheckoutRequest request) {
        long userId = request != null && request.userId() != null ? request.userId() : 1L;
        long productId = request != null && request.productId() != null ? request.productId() : 1L;
        int quantity = request != null && request.quantity() > 0 ? request.quantity() : 1;

        // Touch the DB first so Hibernate borrows a physical Hikari connection immediately.
        long productCount = productRepository.count();

        try {
            Thread.sleep(50);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Checkout interrupted", e);
        }

        OrderEntity saved = orderRepository.save(new OrderEntity(
                userId,
                productId,
                quantity,
                BigDecimal.valueOf(29.99 * quantity),
                "CHECKED_OUT",
                Instant.now()
        ));

        return Map.of(
                "status", "CONFIRMED",
                "orderId", saved.getId(),
                "catalogSize", productCount
        );
    }

    public record CheckoutRequest(Long userId, Long productId, int quantity) {
    }
}
