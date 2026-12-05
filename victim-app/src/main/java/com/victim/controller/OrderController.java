package com.victim.controller;

import com.victim.entity.OrderEntity;
import com.victim.repo.OrderRepository;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

@RestController
@RequestMapping("/orders")
public class OrderController {

    private final OrderRepository orderRepository;

    public OrderController(OrderRepository orderRepository) {
        this.orderRepository = orderRepository;
    }

    /**
     * Runs an unindexed full table scan over ~50k seeded order rows.
     */
    @GetMapping
    public List<OrderEntity> getOrdersByUser(@RequestParam Long userId) {
        return orderRepository.findByUserId(userId);
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public OrderEntity createOrder(@RequestBody(required = false) CreateOrderRequest request) {
        long userId = request != null && request.userId() != null ? request.userId() : 1L;
        long productId = request != null && request.productId() != null ? request.productId() : 1L;
        int quantity = request != null && request.quantity() > 0 ? request.quantity() : 1;
        BigDecimal total = request != null && request.totalAmount() != null
                ? request.totalAmount()
                : BigDecimal.valueOf(19.99 * quantity);

        OrderEntity order = new OrderEntity(userId, productId, quantity, total, "CREATED", Instant.now());
        return orderRepository.save(order);
    }

    public record CreateOrderRequest(Long userId, Long productId, int quantity, BigDecimal totalAmount) {
    }
}
