package com.project.young.productservice.dataaccess.search;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.project.young.productservice.domain.valueobject.AttributeDataType;

import java.math.BigDecimal;
import java.util.List;

/**
 * Search projection. brandKey is the normalized filter key; brandLabel is the display name.
 * Root specifications describe the product. Attribute filters target the effective attributes of a variant.
 */
public record OpenSearchProductDocument(
        String id, Long categoryId, String name, String brand,
        String brandKey, String brandLabel, String description, String mainImageUrl,
        BigDecimal basePrice, String productStatus, String categoryStatus, String createdAt, long catalogRevision,
        boolean documentReady,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Attribute> specifications,
        @JsonInclude(JsonInclude.Include.NON_EMPTY) List<Variant> variants
) {
    public OpenSearchProductDocument {
        specifications = specifications == null ? List.of() : List.copyOf(specifications);
        variants = variants == null ? List.of() : List.copyOf(variants);
    }

    OpenSearchProductDocument withoutSpecificationsAndVariants() {
        return new OpenSearchProductDocument(id, categoryId, name, brand, brandKey, brandLabel, description,
                mainImageUrl, basePrice, productStatus, categoryStatus, createdAt, catalogRevision, documentReady,
                List.of(), List.of());
    }

    /** Effective attributes combine the product's fixed specifications with this variant's selected options. */
    public record Variant(String id, String status, BigDecimal price, String mainImageUrl, List<Attribute> attributes) {
        public Variant {
            attributes = List.copyOf(attributes);
        }
    }

    /** A canonical value with one populated value field. dateValue uses ISO yyyy-MM-dd. */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Attribute(
            String attributeId, String code, String valueId, AttributeDataType dataType,
            String keywordValue, BigDecimal numberValue, Boolean booleanValue, String dateValue,
            AttributeSource source
    ) {
    }

    public enum AttributeSource {
        FIXED, OPTION
    }
}
