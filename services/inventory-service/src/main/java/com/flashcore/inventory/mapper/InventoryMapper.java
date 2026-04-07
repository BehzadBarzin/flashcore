package com.flashcore.inventory.mapper;

import com.flashcore.inventory.domain.Inventory;
import com.flashcore.inventory.dto.InventoryDto;
import org.mapstruct.Mapper;

@Mapper
public interface InventoryMapper {
    InventoryDto toDto(Inventory inventory);
}