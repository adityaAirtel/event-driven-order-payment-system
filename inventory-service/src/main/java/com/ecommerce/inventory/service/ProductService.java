package com.ecommerce.inventory.service;

import com.ecommerce.inventory.config.RedisConfig;
import com.ecommerce.inventory.dto.CreateProductRequest;
import com.ecommerce.inventory.dto.ProductResponse;
import com.ecommerce.inventory.entity.Product;
import com.ecommerce.inventory.exception.DuplicateResourceException;
import com.ecommerce.inventory.exception.ResourceNotFoundException;
import com.ecommerce.inventory.repository.ProductRepository;
import org.springframework.cache.Cache;
import org.springframework.cache.CacheManager;
import org.springframework.cache.annotation.CacheEvict;
import org.springframework.cache.annotation.Cacheable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.UUID;

@Service
public class ProductService {

    private final ProductRepository productRepository;
    private final CacheManager cacheManager;

    public ProductService(ProductRepository productRepository, CacheManager cacheManager) {
        this.productRepository = productRepository;
        this.cacheManager = cacheManager;
    }

    @Transactional
    public ProductResponse createProduct(CreateProductRequest request) {
        String normalizedSku = request.sku().trim().toUpperCase();
        if (productRepository.existsBySku(normalizedSku)) {
            throw new DuplicateResourceException("Product already exists with SKU: " + normalizedSku);
        }
        Product product = new Product(
                normalizedSku,
                request.name().trim(),
                request.price(),
                request.availableStock()
        );
        return ProductResponse.from(productRepository.save(product));
    }

    @Cacheable(value = RedisConfig.PRODUCTS_CACHE, key = "#id")
    @Transactional(readOnly = true)
    public ProductResponse getProduct(UUID id) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + id));
        return ProductResponse.from(product);
    }

    @Transactional(readOnly = true)
    public List<ProductResponse> getAllProducts() {
        return productRepository.findAll()
                .stream()
                .map(ProductResponse::from)
                .toList();
    }

    @CacheEvict(value = RedisConfig.PRODUCTS_CACHE, key = "#id")
    @Transactional
    public ProductResponse addStock(UUID id, int additionalStock) {
        Product product = productRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found: " + id));
        product.addAvailableStock(additionalStock);
        return ProductResponse.from(productRepository.save(product));
    }

    public void evictProductCaches(Collection<UUID> productIds) {
        Cache cache = cacheManager.getCache(RedisConfig.PRODUCTS_CACHE);
        if (cache != null) {
            productIds.forEach(cache::evict);
        }
    }
}
