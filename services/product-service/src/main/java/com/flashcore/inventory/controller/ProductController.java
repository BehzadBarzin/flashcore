package com.flashcore.inventory.controller;

import com.flashcore.inventory.dto.*;
import com.flashcore.inventory.service.ProductService;
import io.micrometer.core.annotation.Timed;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;

// @Validated at the class level enables @Min/@Max/@NotBlank on @RequestParam
// and @PathVariable. Without it, those constraints are ignored.
// @Valid on method parameters enables bean validation on @RequestBody.
@Slf4j
@RestController
@RequestMapping("/api/v1/products")
@RequiredArgsConstructor
@Validated
public class ProductController {

    private final ProductService productService;

    // ─── READ ENDPOINTS ───────────────────────────────────────────────────────

    @GetMapping("/{id}")
    @Timed(value = "http.product.getById")
    public ResponseEntity<ProductDto> getProduct(@PathVariable @Min(1) Long id) {
        return ResponseEntity.ok(productService.getProductById(id));
    }

    @GetMapping("/sku/{sku}")
    public ResponseEntity<ProductDto> getProductBySku(
            @PathVariable @NotBlank String sku) {
        return ResponseEntity.ok(productService.getProductBySku(sku));
    }

    @GetMapping
    public ResponseEntity<ProductPageResponse> listProducts(
            @RequestParam @Min(1) Long categoryId,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ResponseEntity.ok(
                productService.listProductsByCategory(categoryId, page, size));
    }

    @GetMapping("/flash-sale")
    public ResponseEntity<ProductPageResponse> listFlashSaleProducts(
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ResponseEntity.ok(productService.listFlashSaleProducts(page, size));
    }

    @GetMapping("/search")
    public ResponseEntity<ProductPageResponse> searchProducts(
            @RequestParam @NotBlank String q,
            @RequestParam(defaultValue = "0") @Min(0) int page,
            @RequestParam(defaultValue = "20") @Min(1) @Max(100) int size) {
        return ResponseEntity.ok(productService.searchProducts(q, page, size));
    }

    // ─── WRITE ENDPOINTS (ADMIN) ──────────────────────────────────────────────

    @PostMapping
    // @PreAuthorize is on the service method — not duplicated here.
    // Keeping authorization on the service layer ensures it is enforced
    // regardless of whether the service is called via HTTP or internally.
    // Putting it only on the controller would allow internal callers to bypass it.
    public ResponseEntity<ProductDto> createProduct(
            @Valid @RequestBody CreateProductRequest request) {
        ProductDto created = productService.createProduct(request);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @PatchMapping("/{id}")
    public ResponseEntity<ProductDto> updateProduct(
            @PathVariable @Min(1) Long id,
            @Valid @RequestBody UpdateProductRequest request) {
        return ResponseEntity.ok(productService.updateProduct(id, request));
    }

    @PutMapping("/{id}/flash-sale")
    public ResponseEntity<ProductDto> activateFlashSale(
            @PathVariable @Min(1) Long id,
            @RequestParam BigDecimal salePrice) {
        return ResponseEntity.ok(productService.activateFlashSale(id, salePrice));
    }

    @DeleteMapping("/{id}/flash-sale")
    public ResponseEntity<Void> deactivateFlashSale(@PathVariable @Min(1) Long id) {
        productService.deactivateFlashSale(id);
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> deleteProduct(@PathVariable @Min(1) Long id) {
        productService.deleteProduct(id);
        return ResponseEntity.noContent().build();
    }
}