package com.ecommerce.search.controller;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.util.ObjectBuilder;
import com.ecommerce.search.entity.ProductDocument;
import com.ecommerce.search.service.impl.SearchServiceImpl;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;

class SearchCategoryTest {

    @Test
    void bindsCategoryIdsAndRetainsSingleCategoryFiltering() throws Exception {
        ElasticsearchClient elasticsearch = mock(ElasticsearchClient.class);
        @SuppressWarnings("unchecked")
        SearchResponse<ProductDocument> response = mock(SearchResponse.class, RETURNS_DEEP_STUBS);
        when(response.hits().hits()).thenReturn(List.of());
        List<Query> categoryFilters = new ArrayList<>();
        when(elasticsearch.search(
                ArgumentMatchers.<Function<SearchRequest.Builder, ObjectBuilder<SearchRequest>>>any(),
                eq(ProductDocument.class)))
                .thenAnswer(invocation -> {
                    Function<SearchRequest.Builder, ObjectBuilder<SearchRequest>> build = invocation.getArgument(0);
                    SearchRequest request = build.apply(new SearchRequest.Builder()).build();
                    categoryFilters.add(request.query().bool().filter().getLast());
                    return response;
                });

        var mvc = MockMvcBuilders.standaloneSetup(new SearchController(new SearchServiceImpl(elasticsearch))).build();
        mvc.perform(get("/api/v1/search").param("categoryIds", "1,2,3")).andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/api/v1/search").param("categoryId", "4")).andExpect(jsonPath("$.code").value(200));

        assertThat(categoryFilters.get(0).terms().field()).isEqualTo("categoryId");
        assertThat(categoryFilters.get(0).terms().terms().value())
                .extracting(FieldValue::longValue).containsExactly(1L, 2L, 3L);
        assertThat(categoryFilters.get(1).term().field()).isEqualTo("categoryId");
        assertThat(categoryFilters.get(1).term().value().longValue()).isEqualTo(4L);
    }
}
