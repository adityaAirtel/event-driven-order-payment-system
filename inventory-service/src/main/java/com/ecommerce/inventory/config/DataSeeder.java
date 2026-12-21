package com.ecommerce.inventory.config;

import com.ecommerce.inventory.entity.Product;
import com.ecommerce.inventory.repository.ProductRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.CommandLineRunner;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.util.List;

@Component
public class DataSeeder implements CommandLineRunner {

    private static final Logger log = LoggerFactory.getLogger(DataSeeder.class);

    private final ProductRepository productRepository;

    public DataSeeder(ProductRepository productRepository) {
        this.productRepository = productRepository;
    }

    @Override
    public void run(String... args) {
        if (productRepository.count() > 0) {
            return;
        }

        List<Product> initialProducts = List.of(
                new Product("IPHONE-16-PRO", "iPhone 16 Pro 256GB", new BigDecimal("1199.00"), 10),
                new Product("KEYCHRON-K8", "Keychron K8 Mechanical Keyboard", new BigDecimal("99.00"), 25),
                new Product("ANKER-USBC-HUB", "Anker 7-in-1 USB-C Hub", new BigDecimal("49.00"), 50)
        );
        productRepository.saveAll(initialProducts);
        log.info("Seeded {} initial products into inventory_db", initialProducts.size());
    }
}
