package com.flashcore.inventory.controller;

import com.flashcore.inventory.dto.*;
import com.flashcore.inventory.service.InventoryService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/inventory")
@RequiredArgsConstructor
@Validated
public class InventoryController {

    private final InventoryService inventoryService;

    @GetMapping("/{productId}")
    public ResponseEntity<InventoryDto> getInventory(
            @PathVariable @Min(1) Long productId) {
        return ResponseEntity.ok(inventoryService.getInventory(productId));
    }

    @PostMapping
    public ResponseEntity<InventoryDto> createInventory(
            @RequestParam @Min(1) Long productId,
            @RequestParam @Min(0) int initialStock) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(inventoryService.createInventory(productId, initialStock));
    }

    // Called by order-service during checkout to reserve stock.
    // This is an inter-service call — the order-service holds a JWT
    // with ROLE_SERVICE which is authorized below (anyRequest().authenticated()).
    @PostMapping("/reserve")
    public ResponseEntity<InventoryDto> reserveStock(
            @Valid @RequestBody ReserveStockRequest request) {
        return ResponseEntity.ok(inventoryService.reserveStock(request));
    }

    // Called by order-service when payment fails or order is cancelled.
    @PostMapping("/{productId}/release")
    public ResponseEntity<InventoryDto> releaseStock(
            @PathVariable @Min(1) Long productId,
            @RequestParam @Min(1) int quantity) {
        return ResponseEntity.ok(inventoryService.releaseStock(productId, quantity));
    }

    // Called by order-service when payment is confirmed.
    @PostMapping("/{productId}/confirm")
    public ResponseEntity<InventoryDto> confirmStock(
            @PathVariable @Min(1) Long productId,
            @RequestParam @Min(1) int quantity) {
        return ResponseEntity.ok(inventoryService.confirmStock(productId, quantity));
    }

    @PutMapping("/{productId}/add-stock")
    public ResponseEntity<InventoryDto> addStock(
            @PathVariable @Min(1) Long productId,
            @Valid @RequestBody StockUpdateRequest request) {
        return ResponseEntity.ok(inventoryService.addStock(productId, request));
    }
}