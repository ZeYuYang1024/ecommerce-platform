package com.ecommerce.search.dto.request;

import lombok.Data;

import java.util.List;

@Data
public class SearchRequest {
    private String keyword;
    private Long categoryId;
    private List<Long> categoryIds;
    private String sort;
    private Integer page = 1;
    private Integer size = 20;
}
