package com.ecommerce.cart.service.impl;

import com.ecommerce.cart.common.CartErrorCode;
import com.ecommerce.cart.dto.CartItem;
import com.ecommerce.cart.client.ProductClient;
import com.ecommerce.cart.service.CartService;
import com.ecommerce.common.dto.SkuBatchVO;
import com.ecommerce.common.result.BusinessException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@Service
public class CartServiceImpl implements CartService {

    private static final String CART_KEY_PREFIX = "cart:user:";
    private static final long CART_TTL_DAYS = 30;
    private static final int MAX_TRANSACTION_ATTEMPTS = 5;

    private final RedisTemplate<String, Object> redisTemplate;
    private final ProductClient productClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public CartServiceImpl(RedisTemplate<String, Object> redisTemplate, ProductClient productClient) {
        this.redisTemplate = redisTemplate;
        this.productClient = productClient;
    }

    private String cartKey(Long userId) {
        return CART_KEY_PREFIX + userId;
    }

    @Override
    public void addItem(Long userId, CartItem item) {
        if (item.getQuantity() == null || item.getQuantity() <= 0) {
            throw new BusinessException(CartErrorCode.INVALID_QUANTITY);
        }
        if (item.getSkuId() == null || item.getSkuId() <= 0) {
            throw new BusinessException(CartErrorCode.PRODUCT_UNAVAILABLE);
        }
        SkuBatchVO snapshot = loadSnapshots(List.of(item.getSkuId())).get(item.getSkuId());
        if (!isAvailable(snapshot)) throw new BusinessException(CartErrorCode.PRODUCT_UNAVAILABLE);
        applySnapshot(item, snapshot);
        if (missingProduct(item)) throw new BusinessException(CartErrorCode.PRODUCT_UNAVAILABLE);
        String key = cartKey(userId);
        String field = String.valueOf(item.getSkuId());

        if (item.getChecked() == null) item.setChecked(true);
        try {
            updateCartAtomically(key, field, current -> {
                if (current == null) return item;
                current.setQuantity(addQuantity(current.getQuantity(), item.getQuantity()));
                if (missingProduct(current)) {
                    current.setSpuId(item.getSpuId());
                    current.setName(item.getName());
                    current.setImage(item.getImage());
                    current.setPrice(item.getPrice());
                }
                return current;
            });
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize cart item", e);
        }
    }

    @Override
    public void updateQuantity(Long userId, Long skuId, int quantity) {
        if (quantity < 0) {
            throw new BusinessException(CartErrorCode.INVALID_QUANTITY);
        }
        String key = cartKey(userId);
        String field = String.valueOf(skuId);

        Object existing = redisTemplate.opsForHash().get(key, field);
        if (existing == null) {
            throw new BusinessException(CartErrorCode.CART_ITEM_NOT_FOUND);
        }

        if (quantity == 0) {
            redisTemplate.opsForHash().delete(key, field);
            return;
        }

        try {
            CartItem item = objectMapper.readValue(existing.toString(), CartItem.class);
            item.setQuantity(quantity);
            redisTemplate.opsForHash().put(key, field, objectMapper.writeValueAsString(item));
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to process cart item", e);
        }
    }

    @Override
    public void removeItem(Long userId, Long skuId) {
        redisTemplate.opsForHash().delete(cartKey(userId), String.valueOf(skuId));
    }

    @Override
    public void clearCart(Long userId) {
        redisTemplate.delete(cartKey(userId));
    }

    @Override
    public List<CartItem> getCart(Long userId) {
        List<CartItem> items = readCart(userId);
        List<Long> skuIds = items.stream().map(CartItem::getSkuId).filter(java.util.Objects::nonNull).toList();
        Map<Long, SkuBatchVO> snapshots = skuIds.isEmpty() ? Map.of() : loadSnapshots(skuIds);
        for (CartItem item : items) {
            SkuBatchVO snapshot = item.getSkuId() == null ? null : snapshots.get(item.getSkuId());
            applySnapshot(item, snapshot);
            item.setAvailable(isAvailable(snapshot) && !missingProduct(item));
        }
        return items;
    }

    private List<CartItem> readCart(Long userId) {
        Map<Object, Object> entries = redisTemplate.opsForHash().entries(cartKey(userId));
        List<CartItem> items = new ArrayList<>();
        for (Object value : entries.values()) {
            try {
                items.add(objectMapper.readValue(value.toString(), CartItem.class));
            } catch (JsonProcessingException ignored) {}
        }
        return items;
    }

    @Override
    public int getCount(Long userId) {
        return readCart(userId).stream().map(CartItem::getQuantity).reduce(0, this::addQuantity);
    }

    private boolean isAvailable(SkuBatchVO sku) {
        return sku != null && Integer.valueOf(1).equals(sku.getSpuStatus())
                && sku.getPrice() != null && sku.getPrice().signum() >= 0;
    }

    private boolean missingProduct(CartItem item) {
        return item.getSpuId() == null || item.getPrice() == null || item.getName() == null || item.getName().isBlank();
    }

    private int addQuantity(int left, int right) {
        try {
            return Math.addExact(left, right);
        } catch (ArithmeticException overflow) {
            throw new BusinessException(CartErrorCode.INVALID_QUANTITY);
        }
    }

    private void updateCartAtomically(String key, String field, java.util.function.UnaryOperator<CartItem> update)
            throws JsonProcessingException {
        for (int attempt = 0; attempt < MAX_TRANSACTION_ATTEMPTS; attempt++) {
            Boolean committed;
            try {
                committed = redisTemplate.execute(new SessionCallback<Boolean>() {
                @Override
                @SuppressWarnings({"unchecked", "rawtypes"})
                public Boolean execute(RedisOperations operations) {
                    operations.watch(key);
                    Object raw = operations.opsForHash().get(key, field);
                    CartItem current = deserialize(raw);
                    CartItem updated = update.apply(current);
                    String serialized;
                    try {
                        serialized = objectMapper.writeValueAsString(updated);
                    } catch (JsonProcessingException e) {
                        throw new CartSerializationException(e);
                    }
                    operations.multi();
                    operations.opsForHash().put(key, field, serialized);
                    operations.expire(key, CART_TTL_DAYS, TimeUnit.DAYS);
                    return operations.exec() != null;
                }
                });
            } catch (CartSerializationException e) {
                throw (JsonProcessingException) e.getCause();
            }
            if (Boolean.TRUE.equals(committed)) return;
        }
        throw new IllegalStateException("Cart changed repeatedly while updating. Retry the request.");
    }

    private CartItem deserialize(Object raw) {
        if (raw == null) return null;
        try {
            return objectMapper.readValue(raw.toString(), CartItem.class);
        } catch (JsonProcessingException ignored) {
            return null;
        }
    }

    private static class CartSerializationException extends RuntimeException {
        private CartSerializationException(JsonProcessingException cause) {
            super(cause);
        }
    }

    private Map<Long, SkuBatchVO> loadSnapshots(List<Long> skuIds) {
        try {
            var result = productClient.getSkus(skuIds);
            if (result != null && result.getCode() == 200 && result.getData() != null) {
                Map<Long, SkuBatchVO> snapshots = new HashMap<>();
                for (SkuBatchVO sku : result.getData()) {
                    if (sku != null && sku.getSkuId() != null) snapshots.put(sku.getSkuId(), sku);
                }
                return snapshots;
            }
        } catch (RuntimeException ignored) {
            // Previously saved cart rows remain readable when the catalog is temporarily unavailable.
        }
        return Map.of();
    }

    private void applySnapshot(CartItem item, SkuBatchVO sku) {
        if (sku == null) return;
        item.setSpuId(sku.getSpuId());
        if (item.getName() == null || item.getName().isBlank()) item.setName(sku.getSkuName());
        if (item.getImage() == null || item.getImage().isBlank()) item.setImage(sku.getImage());
        item.setPrice(sku.getPrice());
    }

    @Override
    public void toggleCheck(Long userId, Long skuId) {
        String key = cartKey(userId);
        String field = String.valueOf(skuId);
        Object existing = redisTemplate.opsForHash().get(key, field);
        if (existing == null) {
            throw new BusinessException(CartErrorCode.CART_ITEM_NOT_FOUND);
        }
        try {
            CartItem item = objectMapper.readValue(existing.toString(), CartItem.class);
            item.setChecked(!Boolean.TRUE.equals(item.getChecked()));
            redisTemplate.opsForHash().put(key, field, objectMapper.writeValueAsString(item));
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to process cart item", e);
        }
    }

    @Override
    public void mergeCart(Long userId, String anonymousToken) {
        String anonKey = CART_KEY_PREFIX + "anon:" + anonymousToken;
        String userKey = cartKey(userId);

        for (int attempt = 0; attempt < MAX_TRANSACTION_ATTEMPTS; attempt++) {
            Boolean committed = redisTemplate.execute(new SessionCallback<Boolean>() {
                @Override
                @SuppressWarnings({"unchecked", "rawtypes"})
                public Boolean execute(RedisOperations operations) {
                    operations.watch(List.of(userKey, anonKey));
                    Map<Object, Object> userEntries = operations.opsForHash().entries(userKey);
                    Map<Object, Object> anonEntries = operations.opsForHash().entries(anonKey);
                    Map<String, Object> mergedEntries = mergeEntries(userEntries, anonEntries);
                    operations.multi();
                    mergedEntries.forEach((field, value) -> operations.opsForHash().put(userKey, field, value));
                    operations.expire(userKey, CART_TTL_DAYS, TimeUnit.DAYS);
                    operations.delete(anonKey);
                    return operations.exec() != null;
                }
            });
            if (Boolean.TRUE.equals(committed)) return;
        }
        throw new IllegalStateException("Cart changed repeatedly while merging. Retry the request.");
    }

    private Map<String, Object> mergeEntries(Map<Object, Object> userEntries, Map<Object, Object> anonEntries) {
        Map<String, Object> mergedEntries = new LinkedHashMap<>();
        userEntries.forEach((field, value) -> mergedEntries.put(field.toString(), value));
        for (Map.Entry<Object, Object> entry : anonEntries.entrySet()) {
            String field = entry.getKey().toString();
            Object currentValue = mergedEntries.get(field);
            if (currentValue == null) {
                mergedEntries.put(field, entry.getValue());
                continue;
            }
            try {
                CartItem anonymousItem = objectMapper.readValue(entry.getValue().toString(), CartItem.class);
                CartItem userItem = objectMapper.readValue(currentValue.toString(), CartItem.class);
                userItem.setQuantity(addQuantity(userItem.getQuantity(), anonymousItem.getQuantity()));
                mergedEntries.put(field, objectMapper.writeValueAsString(userItem));
            } catch (JsonProcessingException ignored) {
                // Keep the user cart entry if a legacy anonymous entry cannot be decoded.
            }
        }
        return mergedEntries;
    }
}
