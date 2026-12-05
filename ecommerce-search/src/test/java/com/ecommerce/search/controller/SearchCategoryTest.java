package com.ecommerce.search.controller;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchRequest;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.util.ObjectBuilder;
import com.ecommerce.common.exception.GlobalExceptionHandler;
import com.ecommerce.search.entity.ProductDocument;
import com.ecommerce.search.service.impl.SearchServiceImpl;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.mockito.ArgumentMatchers;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SearchCategoryTest {

    private final ElasticsearchClient elasticsearch = mock(ElasticsearchClient.class);
    private final MockMvc mvc = MockMvcBuilders.standaloneSetup(new SearchController(new SearchServiceImpl(elasticsearch)))
            .setControllerAdvice(new GlobalExceptionHandler())
            .build();

    @Test
    void bindsCategoryIdsAndRetainsSingleCategoryFiltering() throws Exception {
        List<SearchRequest> requests = captureSearchRequests(0);
        mvc.perform(get("/api/v1/search").param("categoryIds", "1,2,3")).andExpect(jsonPath("$.code").value(200));
        mvc.perform(get("/api/v1/search").param("categoryId", "4")).andExpect(jsonPath("$.code").value(200));

        Query multiCategory = requests.get(0).query().bool().filter().getLast();
        assertThat(multiCategory.terms().field()).isEqualTo("categoryId");
        assertThat(multiCategory.terms().terms().value())
                .extracting(FieldValue::longValue).containsExactly(1L, 2L, 3L);
        Query singleCategory = requests.get(1).query().bool().filter().getLast();
        assertThat(singleCategory.term().field()).isEqualTo("categoryId");
        assertThat(singleCategory.term().value().longValue()).isEqualTo(4L);
    }

    @ParameterizedTest
    @CsvSource({
            "0,20", "-1,20", "'',20", "1,0", "1,-1", "1,''", "1,10001",
            "501,20", "2147483647,20", "214748366,20"
    })
    void rejectsInvalidPaginationBeforeSearching(String page, String size) throws Exception {
        mvc.perform(get("/api/v1/search").param("page", page).param("size", size))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(90010003));

        verifyNoInteractions(elasticsearch);
    }

    @ParameterizedTest
    @CsvSource({
            "2,20,20,20,42,42",
            "500,20,9980,20,12345,10000",
            "334,30,9990,10,12345,10000",
            "10000,1,9999,1,12345,10000",
            "1,10000,0,10000,12345,10000"
    })
    void keepsSearchWithinResultWindow(int page, int size, int from, int fetchSize, long total, long accessibleTotal)
            throws Exception {
        List<SearchRequest> requests = captureSearchRequests(total);

        mvc.perform(get("/api/v1/search").param("page", String.valueOf(page)).param("size", String.valueOf(size)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(200))
                .andExpect(jsonPath("$.data.page").value(page))
                .andExpect(jsonPath("$.data.size").value(size))
                .andExpect(jsonPath("$.data.total").value(accessibleTotal));

        assertThat(requests).singleElement().satisfies(request -> {
            assertThat(request.from()).isEqualTo(from);
            assertThat(request.size()).isEqualTo(fetchSize);
        });
    }

    private List<SearchRequest> captureSearchRequests(long total) throws Exception {
        @SuppressWarnings("unchecked")
        SearchResponse<ProductDocument> response = mock(SearchResponse.class, RETURNS_DEEP_STUBS);
        when(response.hits().hits()).thenReturn(List.of());
        when(response.hits().total().value()).thenReturn(total);
        List<SearchRequest> requests = new ArrayList<>();
        when(elasticsearch.search(
                ArgumentMatchers.<Function<SearchRequest.Builder, ObjectBuilder<SearchRequest>>>any(),
                eq(ProductDocument.class)))
                .thenAnswer(invocation -> {
                    Function<SearchRequest.Builder, ObjectBuilder<SearchRequest>> build = invocation.getArgument(0);
                    requests.add(build.apply(new SearchRequest.Builder()).build());
                    return response;
                });
        return requests;
    }
}
