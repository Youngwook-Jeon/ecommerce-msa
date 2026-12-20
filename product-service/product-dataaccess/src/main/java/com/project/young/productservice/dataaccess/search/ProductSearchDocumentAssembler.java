package com.project.young.productservice.dataaccess.search;

import com.project.young.productservice.dataaccess.entity.ProductEntity;
import com.project.young.productservice.dataaccess.mapper.OpenSearchProductDocumentMapper;
import com.project.young.productservice.dataaccess.search.OpenSearchProductDocument.Attribute;
import com.project.young.productservice.dataaccess.search.OpenSearchProductDocument.AttributeSource;
import com.project.young.productservice.dataaccess.search.OpenSearchProductDocument.Variant;
import com.project.young.productservice.domain.valueobject.AttributeDataType;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Assembles documents inside the caller's catalog snapshot transaction. */
@Component
public class ProductSearchDocumentAssembler {
    private final NamedParameterJdbcTemplate jdbc;
    private final OpenSearchProductDocumentMapper mapper;

    public ProductSearchDocumentAssembler(NamedParameterJdbcTemplate jdbc, OpenSearchProductDocumentMapper mapper) {
        this.jdbc = jdbc;
        this.mapper = mapper;
    }

    public List<OpenSearchProductDocument> assemble(List<ProductEntity> products, Map<UUID, Long> revisions) {
        var ids = products.stream().filter(product -> product.getCategory() != null).map(ProductEntity::getId).toList();
        var specifications = new HashMap<UUID, List<Attribute>>();
        var variants = new HashMap<UUID, List<Variant>>();
        if (!ids.isEmpty()) {
            var parameters = Map.of("productIds", ids);
            readSpecifications(parameters, specifications);
            var options = readSelectedOptions(parameters);
            readVariants(parameters, specifications, options, variants);
        }
        return products.stream().map(product -> {
            UUID id = product.getId();
            Long revision = revisions.get(id);
            if (revision == null || revision < 1) {
                throw new IllegalStateException("Product search revision is missing");
            }
            return mapper.toDocument(product, revision, specifications.getOrDefault(id, List.of()),
                    variants.getOrDefault(id, List.of()));
        }).toList();
    }

    private void readSpecifications(Map<String, List<UUID>> parameters, Map<UUID, List<Attribute>> specifications) {
        jdbc.query("""
                SELECT pa.product_id, a.id AS attribute_id, a.code, av.id AS value_id, av.data_type,
                       av.text_value, av.numeric_value, av.boolean_value, av.date_value
                FROM product_attributes pa
                JOIN attribute_definitions a ON a.id = pa.attribute_id
                JOIN attribute_values av ON (av.attribute_id, av.id) = (pa.attribute_id, pa.attribute_value_id)
                WHERE pa.product_id IN (:productIds)
                ORDER BY pa.product_id, a.code, av.id
                """, parameters, rs -> {
            UUID productId = rs.getObject("product_id", UUID.class);
            specifications.computeIfAbsent(productId, ignored -> new ArrayList<>()).add(attribute(rs, AttributeSource.FIXED));
        });
    }

    private Map<UUID, List<Attribute>> readSelectedOptions(Map<String, List<UUID>> parameters) {
        var options = new HashMap<UUID, List<Attribute>>();
        jdbc.query("""
                SELECT v.id AS variant_id, a.id AS attribute_id, a.code, av.id AS value_id, av.data_type,
                       av.text_value, av.numeric_value, av.boolean_value, av.date_value
                FROM product_variants v
                JOIN variant_option_values selection ON selection.variant_id = v.id
                JOIN product_option_values pv ON pv.id = selection.product_option_value_id
                JOIN product_option_groups pg ON pg.id = pv.product_option_group_id AND pg.product_id = v.product_id
                JOIN option_groups og ON og.id = pg.option_group_id
                JOIN option_values ov ON ov.id = pv.option_value_id AND ov.option_group_id = og.id
                JOIN attribute_definitions a ON a.id = og.attribute_id
                JOIN attribute_values av ON (av.attribute_id, av.id) = (a.id, ov.attribute_value_id)
                WHERE v.product_id IN (:productIds) AND v.status <> 'DELETED'
                  AND pg.status = 'ACTIVE' AND pv.status = 'ACTIVE'
                  AND og.status = 'ACTIVE' AND ov.status = 'ACTIVE'
                ORDER BY v.id, a.code, av.id
                """, parameters, rs -> {
            UUID variantId = rs.getObject("variant_id", UUID.class);
            options.computeIfAbsent(variantId, ignored -> new ArrayList<>()).add(attribute(rs, AttributeSource.OPTION));
        });
        return options;
    }

    private void readVariants(Map<String, List<UUID>> parameters, Map<UUID, List<Attribute>> specifications,
                              Map<UUID, List<Attribute>> options, Map<UUID, List<Variant>> variants) {
        jdbc.query("""
                SELECT id, product_id, status, calculated_price, main_image_url
                FROM product_variants
                WHERE product_id IN (:productIds) AND status <> 'DELETED'
                ORDER BY product_id, id
                """, parameters, rs -> {
            UUID productId = rs.getObject("product_id", UUID.class);
            UUID variantId = rs.getObject("id", UUID.class);
            List<Attribute> attributes = new ArrayList<>(specifications.getOrDefault(productId, List.of()));
            attributes.addAll(options.getOrDefault(variantId, List.of()));
            var variant = new Variant(variantId.toString(), rs.getString("status"), rs.getBigDecimal("calculated_price"),
                    rs.getString("main_image_url"), attributes);
            variants.computeIfAbsent(productId, ignored -> new ArrayList<>()).add(variant);
        });
    }

    private static Attribute attribute(ResultSet rs, AttributeSource source) throws SQLException {
        LocalDate date = rs.getObject("date_value", LocalDate.class);
        return new Attribute(rs.getString("attribute_id"), rs.getString("code"), rs.getString("value_id"),
                AttributeDataType.valueOf(rs.getString("data_type")), rs.getString("text_value"), rs.getBigDecimal("numeric_value"),
                rs.getObject("boolean_value", Boolean.class), date == null ? null : date.toString(), source);
    }
}
