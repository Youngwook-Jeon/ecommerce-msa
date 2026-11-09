package com.project.young.productservice.it;

import com.project.young.common.domain.valueobject.ProductId;
import com.project.young.productservice.ProductServiceMain;
import com.project.young.productservice.application.dto.command.SetProductSpecificationCommand;
import com.project.young.productservice.application.service.ProductAttributePolicyValidator;
import com.project.young.productservice.application.service.ProductSpecificationService;
import com.project.young.productservice.domain.repository.ProductRepository;
import org.junit.jupiter.api.Test;
import org.flywaydb.core.Flyway;
import org.springframework.core.io.ClassPathResource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(classes = ProductServiceMain.class)
@ActiveProfiles("test")
@Testcontainers
class ProductCatalogSeedMigrationTest {
    @Container
    static PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:18-alpine")
            .withDatabaseName("seed_reset").withUsername("testuser").withPassword("testpass");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> postgres.getJdbcUrl() + "&currentSchema=product");
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);
    }

    @Autowired Flyway flyway;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactions;
    @Autowired ProductRepository products;
    @Autowired ProductAttributePolicyValidator policies;
    @Autowired ProductSpecificationService specifications;

    @Test
    @Transactional
    void seeded_products_satisfy_application_policies_and_empty_drafts_can_be_edited() {
        assertThat(count("products")).isEqualTo(8);
        assertThat(count("product_attributes")).isEqualTo(44);
        assertThat(count("product_variants")).isEqualTo(35);
        assertThat(count("product_catalog_versions")).isEqualTo(8);
        assertThat(count("product_catalog_outbox")).isEqualTo(8);
        assertThat(count("product_catalog_change_history")).isEqualTo(8);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM product.option_groups WHERE attribute_id IS NULL", Long.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM product.option_values WHERE attribute_value_id IS NULL", Long.class)).isZero();
        productIds().forEach(id -> policies.validate(products.findById(new ProductId(id)).orElseThrow()));

        UUID draft = jdbc.queryForObject("SELECT id FROM product.products WHERE name = 'Laptop Draft - Specifications Empty'", UUID.class);
        UUID attribute = jdbc.queryForObject("SELECT id FROM product.attribute_definitions WHERE code = 'cpu_family'", UUID.class);
        UUID value = jdbc.queryForObject("SELECT id FROM product.attribute_values WHERE text_value = 'INTEL_CORE_ULTRA_5'", UUID.class);
        specifications.setSpecification(draft, attribute, new SetProductSpecificationCommand(value), 1);
        assertThat(specifications.specifications(draft).version()).isEqualTo(2);
        assertThat(specifications.specifications(draft).specifications()).hasSize(1);
    }

    @Test
    void flyway_applies_the_reseed_once_and_preserves_rows_on_subsequent_migrations() {
        List<UUID> previous = productIds();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        assertThat(productIds()).containsExactlyElementsOf(previous);
        assertThat(flyway.info().current().getVersion().getVersion()).isEqualTo("23");
        assertThat(count("product_attributes")).isEqualTo(44);
        assertThat(jdbc.queryForObject("SELECT last_value FROM product.categories_id_seq", Long.class)).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT min(revision) FROM product.product_catalog_versions", Long.class)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT max(revision) FROM product.product_catalog_versions", Long.class)).isEqualTo(1);
    }

    @Test
    void a_failed_reseed_rolls_back_deletions_and_insertions() throws Exception {
        List<UUID> previous = productIds();
        String sql = new ClassPathResource("db/migration/V23__reseed_attribute_aware_product_catalog.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        String brokenSql = sql.replace("-- Temporary manifest", "SELECT 1 / 0;\n-- Temporary manifest");
        assertThatThrownBy(() -> new TransactionTemplate(transactions).executeWithoutResult(
                transaction -> jdbc.execute(brokenSql))).isInstanceOf(DataAccessException.class);
        assertThat(productIds()).containsExactlyInAnyOrderElementsOf(previous);
        assertThat(count("product_attributes")).isEqualTo(44);
        assertThat(count("product_catalog_outbox")).isEqualTo(8);
    }

    private List<UUID> productIds() {
        return jdbc.query("SELECT id FROM product.products ORDER BY id", (row, index) -> row.getObject(1, UUID.class));
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT count(*) FROM product." + table, Long.class);
    }

}
