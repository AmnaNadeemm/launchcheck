package com.victim.controller;

import com.victim.entity.Product;
import com.victim.repo.ProductRepository;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/products")
public class ProductController {

    private final ProductRepository productRepository;

    public ProductController(ProductRepository productRepository) {
        this.productRepository = productRepository;
    }

    /**
     * Deliberately unpaginated: returns every product row in a single payload.
     */
    @GetMapping
    public List<Product> getAllProducts() {
        return productRepository.findAll();
    }
}
