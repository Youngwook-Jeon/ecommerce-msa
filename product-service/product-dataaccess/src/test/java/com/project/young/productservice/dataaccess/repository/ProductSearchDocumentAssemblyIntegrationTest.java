package com.project.young.productservice.dataaccess.repository;

import com.project.young.productservice.application.exception.ProductSearchSynchronizationDeferredException;
import com.project.young.productservice.dataaccess.config.ProductDataAccessConfig;
import com.project.young.productservice.dataaccess.mapper.OpenSearchProductDocumentMapper;
import com.project.young.productservice.dataaccess.search.OpenSearchProductDocument;
import com.project.young.productservice.dataaccess.search.OpenSearchProductDocument.Attribute;
import com.project.young.productservice.dataaccess.search.OpenSearchProductDocument.AttributeSource;
import com.project.young.productservice.dataaccess.search.ProductSearchDocumentAssembler;
import com.project.young.productservice.dataaccess.search.ProductSearchIndexBatchReader;
import com.project.young.productservice.dataaccess.search.ProductSearchIndexVerificationReader;
import com.project.young.productservice.dataaccess.search.ProductSearchSynchronizationReader;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.context.ContextConfiguration;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyMap;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@DataJpaTest
@Testcontainers
@ContextConfiguration(classes = ProductSearchDocumentAssemblyIntegrationTest.Config.class)
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class ProductSearchDocumentAssemblyIntegrationTest {

    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:18-alpine")
            .withDatabaseName("search_documents").withUsername("testuser").withPassword("testpass");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
        registry.add("spring.jpa.hibernate.ddl-auto", () -> "none");
        registry.add("spring.flyway.enabled", () -> "true");
    }

    @Autowired private JdbcTemplate jdbc;
    @Autowired private ProductSearchIndexBatchReader batches;
    @Autowired private ProductSearchSynchronizationReader synchronization;
    @Autowired private ProductSearchIndexVerificationReader verification;
    @MockitoSpyBean private NamedParameterJdbcTemplate batchQueries;

    @Test
    void assembles_the_same_documents_across_all_paths_and_queries_related_rows_per_batch() {
        UUID id = jdbc.queryForObject("SELECT id FROM products WHERE name = 'Aster Air 14'", UUID.class);
        jdbc.update("UPDATE products SET created_at = now() + interval '1 minute' WHERE id = ?", id);

        clearInvocations(batchQueries);
        var batch = batches.read(null, 100);
        assertThat(batch).hasSize(8);
        verify(batchQueries, times(3)).query(anyString(), anyMap(), any(RowCallbackHandler.class));

        clearInvocations(batchQueries);
        assertThat(batches.read(null, 1)).containsExactly(batch.getFirst());
        verify(batchQueries, times(3)).query(anyString(), anyMap(), any(RowCallbackHandler.class));

        var full = batch.stream().filter(document -> document.id().equals(id.toString())).findFirst().orElseThrow();
        assertThat(full).isEqualTo(synchronization.read(id, 1L)).isEqualTo(verification.read().sample());
        assertThatThrownBy(() -> synchronization.read(id, 2L))
                .isInstanceOf(ProductSearchSynchronizationDeferredException.class);
        assertThat(full.specifications()).extracting(Attribute::code)
                .containsExactly("cpu_family", "release_date", "screen_size", "touchscreen", "weight");
        assertThat(full.specifications()).allMatch(attribute -> attribute.source() == AttributeSource.FIXED);
        assertThat(full.specifications()).anyMatch(attribute -> "2026-03-01".equals(attribute.dateValue()));

        assertThat(full.variants()).hasSize(8).allSatisfy(variant -> {
            assertThat(variant.status()).isEqualTo("ACTIVE");
            assertThat(variant.mainImageUrl()).isEqualTo("https://placehold.co/800x600?text=Laptop");
            assertThat(variant.attributes()).containsAll(full.specifications());
            var selected = variant.attributes().stream().filter(attribute -> attribute.source() == AttributeSource.OPTION).toList();
            assertThat(selected).extracting(Attribute::code).containsExactly("color", "ram_capacity", "storage_capacity");
            var expectedValueIds = jdbc.queryForList("""
                    SELECT ov.attribute_value_id
                    FROM variant_option_values vo
                    JOIN product_option_values pv ON pv.id = vo.product_option_value_id
                    JOIN option_values ov ON ov.id = pv.option_value_id
                    WHERE vo.variant_id = ?
                    """, UUID.class, UUID.fromString(variant.id()));
            assertThat(selected).extracting(Attribute::valueId)
                    .containsExactlyInAnyOrderElementsOf(expectedValueIds.stream().map(UUID::toString).toList());
        });
        assertThat(full.variants()).anySatisfy(variant -> {
            assertThat(variant.price()).isEqualByComparingTo(new BigDecimal("1269.00"));
            assertThat(variant.attributes()).anyMatch(attribute -> "ram_capacity".equals(attribute.code())
                    && attribute.numberValue().compareTo(BigDecimal.valueOf(32)) == 0);
        });
        var fixedOnly = batch.stream().filter(document -> "Aster Essential 14".equals(document.name())).findFirst().orElseThrow();
        assertThat(fixedOnly.variants()).singleElement().satisfies(variant -> {
            assertThat(variant.attributes()).isEqualTo(fixedOnly.specifications());
            assertThat(variant.attributes()).anyMatch(attribute -> Boolean.FALSE.equals(attribute.booleanValue()));
        });
        var emptyDraft = batch.stream().filter(document -> "Laptop Draft - Specifications Empty".equals(document.name()))
                .findFirst().orElseThrow();
        assertThat(emptyDraft.specifications()).isEmpty();
        assertThat(emptyDraft.variants()).isEmpty();

        var paged = new ArrayList<OpenSearchProductDocument>();
        paged.addAll(batches.read(null, 4));
        paged.addAll(batches.read(UUID.fromString(paged.getLast().id()), 4));
        assertThat(paged).containsExactlyElementsOf(batch);

        String removedVariantId = full.variants().getFirst().id();
        jdbc.update("UPDATE product_variants SET status = 'DELETED' WHERE id = ?", UUID.fromString(removedVariantId));
        jdbc.update("""
                UPDATE product_option_values SET status = 'INACTIVE'
                WHERE product_option_group_id IN (
                    SELECT pg.id FROM product_option_groups pg
                    JOIN option_groups og ON og.id = pg.option_group_id
                    JOIN attribute_definitions a ON a.id = og.attribute_id
                    WHERE pg.product_id = ? AND a.code = 'color'
                )
                """, id);
        jdbc.update("UPDATE product_catalog_versions SET revision = 2 WHERE product_id = ?", id);
        var refreshed = synchronization.read(id, 2L);
        assertThat(refreshed.variants()).hasSize(7).noneMatch(variant -> variant.id().equals(removedVariantId));
        assertThat(refreshed.variants()).allSatisfy(variant ->
                assertThat(variant.attributes()).extracting(Attribute::code).doesNotContain("color"));
        assertThat(refreshed).isEqualTo(verification.read().sample());
        assertThat(batches.read(null, 100)).contains(refreshed);
    }

    @Configuration
    @Import({ProductDataAccessConfig.class, ProductSearchDocumentAssembler.class, OpenSearchProductDocumentMapper.class,
            ProductSearchIndexBatchReader.class, ProductSearchSynchronizationReader.class, ProductSearchIndexVerificationReader.class})
    static class Config {
    }
}
