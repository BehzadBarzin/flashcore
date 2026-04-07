package com.flashcore.order.controller;

import com.flashcore.order.dto.CreateOrderRequest;
import com.flashcore.order.dto.OrderDto;
import com.flashcore.order.service.OrderService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.Page;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

import java.math.BigDecimal;

@Slf4j
@RestController
@RequestMapping("/api/v1/orders")
@RequiredArgsConstructor
@Validated
public class OrderController {

    private final OrderService orderService;

    // @AuthenticationPrincipal resolves the principal from the SecurityContext.
    // In JwtAuthenticationFilter.populateSecurityContextFromHeaders(), we set
    // the principal to the userId String. Here we receive it directly —
    // no need to parse the JWT again or call auth-service.
    @PostMapping
    public ResponseEntity<OrderDto> createOrder(
            @AuthenticationPrincipal String userIdStr,
            @Valid @RequestBody CreateOrderRequest request,
            // In a real system, userEmail and unitPrice would come from
            // feign calls to auth-service and product-service respectively.
            // For brevity, they are passed as headers here.
            @RequestHeader("X-User-Email") String userEmail,
            @RequestHeader("X-Unit-Price") BigDecimal unitPrice) {

        Long userId = Long.parseLong(userIdStr);
        OrderDto created = orderService.createOrder(userId, request, userEmail, unitPrice);
        return ResponseEntity.status(HttpStatus.CREATED).body(created);
    }

    @GetMapping
    public ResponseEntity<Page<OrderDto>> getOrderHistory(
            @AuthenticationPrincipal String userIdStr,
            @RequestParam(defaultValue = "0")  int page,
            @RequestParam(defaultValue = "20") int size) {

        Long userId = Long.parseLong(userIdStr);
        return ResponseEntity.ok(orderService.getOrderHistory(userId, page, size));
    }

    @GetMapping("/{orderId}")
    public ResponseEntity<OrderDto> getOrder(
            @AuthenticationPrincipal String userIdStr,
            @PathVariable @Min(1) Long orderId) {

        Long userId = Long.parseLong(userIdStr);
        return ResponseEntity.ok(orderService.getOrder(userId, orderId));
    }

    @PostMapping("/{orderId}/cancel")
    public ResponseEntity<OrderDto> cancelOrder(
            @AuthenticationPrincipal String userIdStr,
            @PathVariable @Min(1) Long orderId) {

        Long userId = Long.parseLong(userIdStr);
        return ResponseEntity.ok(orderService.cancelOrder(userId, orderId));
    }

    @PostMapping("/{orderId}/confirm")
    public ResponseEntity<OrderDto> confirmOrder(
            @AuthenticationPrincipal String userIdStr,
            @PathVariable @Min(1) Long orderId) {

        Long userId = Long.parseLong(userIdStr);
        return ResponseEntity.ok(orderService.confirmOrder(userId, orderId));
    }
}