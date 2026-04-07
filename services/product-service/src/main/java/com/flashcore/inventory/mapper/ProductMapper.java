package com.flashcore.inventory.mapper;

import com.flashcore.inventory.domain.Product;
import com.flashcore.inventory.dto.CreateProductRequest;
import com.flashcore.inventory.dto.ProductDto;
import com.flashcore.inventory.dto.UpdateProductRequest;
import org.mapstruct.*;

// componentModel = "spring" is set globally in pom.xml compiler args,
// so we don't need to repeat it here. MapStruct generates a
// ProductMapperImpl class annotated with @Component at compile time.
//
// Why MapStruct over manual mapping?
// Manual mapping is error-prone when entities have 15+ fields:
// developers forget to map new fields, causing silent data loss.
// MapStruct's unmappedTargetPolicy = ERROR (set in pom.xml) makes the
// build fail if any target field has no source — you cannot forget a field.
// It also runs at compile time, so there's zero runtime reflection overhead
// (unlike ModelMapper which uses reflection and is ~10x slower).
@Mapper
public interface ProductMapper {

    // MapStruct maps identically-named fields automatically.
    // Fields that don't exist on the target (e.g. searchVector) are
    // explicitly ignored below to satisfy the ERROR policy.
    @Mapping(target = "id", ignore = true)
    @Mapping(target = "flashSalePrice", ignore = true)
    @Mapping(target = "flashSaleActive", constant = "false")
    @Mapping(target = "active", constant = "true")
    @Mapping(target = "searchVector", ignore = true)
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    @Mapping(target = "version", ignore = true)
    Product toEntity(CreateProductRequest request);

    // toDto maps entity → DTO.
    // searchVector is a binary PostgreSQL-internal representation;
    // it has no meaning outside the database and is never sent to clients.
    @Mapping(target = "flashSalePrice",
            source = "flashSalePrice",
            nullValuePropertyMappingStrategy = NullValuePropertyMappingStrategy.SET_TO_NULL)
    ProductDto toDto(Product product);

    // Partial update: apply non-null request fields onto an existing entity.
    // @BeanMapping with IGNORE means: if a request field is null,
    // leave the entity field unchanged. This implements PATCH semantics
    // without requiring the client to send unchanged fields.
    //
    // @MappingTarget tells MapStruct that 'product' is the output, not the input.
    @BeanMapping(nullValuePropertyMappingStrategy = NullValuePropertyMappingStrategy.IGNORE)
    @Mapping(target = "id", ignore = true)
    @Mapping(target = "sku", ignore = true)        // SKU is immutable after creation
    @Mapping(target = "categoryId", ignore = true) // category change = product move, handle separately
    @Mapping(target = "searchVector", ignore = true)
    @Mapping(target = "createdAt", ignore = true)
    @Mapping(target = "updatedAt", ignore = true)
    @Mapping(target = "version", ignore = true)
    void updateEntityFromRequest(UpdateProductRequest request, @MappingTarget Product product);
}