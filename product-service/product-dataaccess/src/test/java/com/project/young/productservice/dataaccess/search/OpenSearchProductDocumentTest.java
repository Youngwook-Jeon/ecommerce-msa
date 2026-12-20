package com.project.young.productservice.dataaccess.search;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.project.young.productservice.dataaccess.search.OpenSearchProductDocument.Attribute;
import com.project.young.productservice.dataaccess.search.OpenSearchProductDocument.AttributeSource;
import com.project.young.productservice.dataaccess.search.OpenSearchProductDocument.Variant;
import com.project.young.productservice.domain.valueobject.AttributeDataType;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class OpenSearchProductDocumentTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void preserves_fields_for_same_variant_and_same_attribute_queries() throws Exception {
        var cpu = new Attribute("cpu", "cpu_family", "ultra-5", AttributeDataType.ENUM,
                "INTEL_CORE_ULTRA_5", null, null, null, AttributeSource.FIXED);
        var ram = new Attribute("ram", "ram_capacity", "ram-32", AttributeDataType.NUMBER,
                null, BigDecimal.valueOf(32), null, null, AttributeSource.OPTION);
        var touch = new Attribute("touch", "touchscreen", "touch-no", AttributeDataType.BOOLEAN,
                null, null, false, null, AttributeSource.FIXED);
        var released = new Attribute("release", "release_date", "march", AttributeDataType.DATE,
                null, null, null, "2026-03-01", AttributeSource.FIXED);
        var document = new OpenSearchProductDocument("product", 3L, "Laptop", null, null, null, null, null,
                new BigDecimal("899.00"), "ACTIVE", "ACTIVE", "2026-10-11T00:00:00Z", 1, true,
                List.of(cpu, touch, released),
                List.of(new Variant("variant", "ACTIVE", new BigDecimal("999.00"), null,
                        List.of(cpu, ram, touch, released))));

        byte[] payload = json.writeValueAsBytes(document);
        assertThat(json.readValue(payload, OpenSearchProductDocument.class)).isEqualTo(document);
        JsonNode fields;
        try (var resource = getClass().getResourceAsStream("/opensearch/products-index.json")) {
            fields = json.readTree(resource).path("mappings").path("properties");
        }
        var variants = fields.path("variants");
        var attributes = variants.path("properties").path("attributes");
        assertThat(variants.path("type").asText()).isEqualTo("nested");
        assertThat(attributes.path("type").asText()).isEqualTo("nested");
        assertThat(fields.at("/specifications/properties")).isEqualTo(attributes.path("properties"));

        var stored = json.readTree(payload);
        var storedAttributes = stored.at("/variants/0/attributes");
        assertThat(storedAttributes.at("/1/numberValue").intValue()).isEqualTo(32);
        assertThat(storedAttributes.at("/1/source").asText()).isEqualTo("OPTION");
        assertThat(storedAttributes.get(1).has("keywordValue")).isFalse();
        assertThat(storedAttributes.at("/2/booleanValue").isBoolean()).isTrue();
        assertThat(storedAttributes.at("/2/booleanValue").booleanValue()).isFalse();
        assertThat(storedAttributes.at("/3/dateValue").asText()).isEqualTo("2026-03-01");
    }

    @Test
    void round_trips_legacy_documents_without_writing_unmapped_fields() throws Exception {
        var document = json.readValue("""
                {"id":"product","catalogRevision":1,"documentReady":true}
                """, OpenSearchProductDocument.class);

        assertThat(document.specifications()).isEmpty();
        assertThat(document.variants()).isEmpty();
        var serialized = json.readTree(json.writeValueAsBytes(document));
        assertThat(serialized.has("specifications")).isFalse();
        assertThat(serialized.has("variants")).isFalse();
    }
}
