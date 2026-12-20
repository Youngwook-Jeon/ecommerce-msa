package com.project.young.productservice.dataaccess.search;

import com.project.young.productservice.dataaccess.catalog.ProductCatalogRevisionStore;

import com.project.young.productservice.dataaccess.entity.ProductEntity;
import com.project.young.productservice.dataaccess.repository.ProductJpaRepository;
import org.junit.jupiter.api.Test;
import org.springframework.data.domain.PageRequest;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class ProductSearchIndexBatchReaderTest {

    @Test
    void mapsEntireBatchAndUsesKeysetInsteadOfOffsetForNextBatch() {
        var repository = mock(ProductJpaRepository.class);
        var assembler = mock(ProductSearchDocumentAssembler.class);
        var revisions = mock(ProductCatalogRevisionStore.class);
        var reader = new ProductSearchIndexBatchReader(repository, assembler, revisions);
        var entity = new ProductEntity();
        entity.setId(UUID.randomUUID());
        var versions = Map.of(entity.getId(), 1L);
        when(revisions.read(List.of(entity.getId()))).thenReturn(versions);
        var document = ProductSearchInitialLoaderTest.document();
        var after = UUID.randomUUID();
        when(repository.findFirstSearchIndexBatch(PageRequest.of(0, 500))).thenReturn(List.of(entity));
        when(repository.findNextSearchIndexBatch(after, PageRequest.of(0, 500))).thenReturn(List.of(entity));
        when(assembler.assemble(List.of(entity), versions)).thenReturn(List.of(document));
        assertThat(reader.read(null, 500)).containsExactly(document);
        assertThat(reader.read(after, 500)).containsExactly(document);
        verify(assembler, times(2)).assemble(List.of(entity), versions);
    }
}
