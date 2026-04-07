package com.flashcore.order.mapper;

import com.flashcore.order.domain.Order;
import com.flashcore.order.dto.OrderDto;
import org.mapstruct.Mapper;

@Mapper
public interface OrderMapper {
    OrderDto toDto(Order order);
}