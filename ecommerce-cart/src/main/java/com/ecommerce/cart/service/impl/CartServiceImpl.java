package com.ecommerce.cart.service.impl;

import com.ecommerce.cart.common.CartErrorCode;
import com.ecommerce.cart.dto.CartItem;
import com.ecommerce.cart.client.ProductClient;
import com.ecommerce.cart.service.CartService;
import com.ecommerce.common.dto.SkuBatchVO;
import com.ecommerce.common.dto.CheckoutCartLine;
import com.ecommerce.common.result.BusinessException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.data.redis.core.RedisOperations;
import org.springframework.data.redis.core.SessionCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;

@Service
public class CartServiceImpl implements CartService {

    private static final String CART_KEY_PREFIX = "cart:user:";
    private static final long CART_TTL_DAYS = 30;
    private static final long ADD_REQUEST_TTL_HOURS = 24;
    private static final Pattern ADD_REQUEST_ID = Pattern.compile("[A-Za-z0-9_-]{1,64}");
    private static final int MAX_TRANSACTION_ATTEMPTS = 5;

    private final StringRedisTemplate redisTemplate;
    private final ProductClient productClient;
    private final ObjectMapper objectMapper = new ObjectMapper();

    public CartServiceImpl(StringRedisTemplate redisTemplate, ProductClient productClient) {
        this.redisTemplate = redisTemplate;
        this.productClient = productClient;
    }

    private String cartKey(Long userId) {
        return CART_KEY_PREFIX + userId;
    }

    @Override
    public boolean addItem(Long userId, CartItem item, String clientRequestId) {
        String key = cartKey(userId);
        AddReceipt receipt = clientRequestId == null ? null
                : addReceipt(key, clientRequestId, item.getSkuId(), item.getQuantity());
        if (receipt != null && receipt.isCommitted(redisTemplate.opsForValue().get(receipt.key()))) return false;
        if (item.getQuantity() == null || item.getQuantity() <= 0) {
            throw new BusinessException(CartErrorCode.INVALID_QUANTITY);
        }
        if (item.getSkuId() == null || item.getSkuId() <= 0) {
            throw new BusinessException(CartErrorCode.PRODUCT_UNAVAILABLE);
        }
        SkuBatchVO snapshot = loadSnapshots(List.of(item.getSkuId()))
                .orElseThrow(() -> new BusinessException(CartErrorCode.CATALOG_UNAVAILABLE))
                .get(item.getSkuId());
        if (!isAvailable(snapshot)) throw new BusinessException(CartErrorCode.PRODUCT_UNAVAILABLE);
        applySnapshot(item, snapshot);
        if (missingProduct(item)) throw new BusinessException(CartErrorCode.PRODUCT_UNAVAILABLE);
        String field = String.valueOf(item.getSkuId());

        if (item.getChecked() == null) item.setChecked(true);
        item.setLineId(UUID.randomUUID().toString());
        item.setAddedCount(0L);
        try {
            return updateCartAtomically(key, field, current -> {
                if (current == null) return item;
                current.setQuantity(addQuantity(current.getQuantity(), item.getQuantity()));
                current.setAddedCount(addedCount(current) + item.getQuantity());
                if (missingProduct(current)) {
                    current.setSpuId(item.getSpuId());
                    current.setName(item.getName());
                    current.setImage(item.getImage());
                    current.setPrice(item.getPrice());
                }
                return current;
            }, receipt);
        } catch (JsonProcessingException e) {
            throw new RuntimeException("Failed to serialize cart item", e);
        }
    }

    @Override
    public boolean hasAddReceipt(Long userId, String clientRequestId, Long skuId, int quantity) {
        if (skuId == null || skuId <= 0) {
            throw new IllegalArgumentException("商品规格标识必须大于0");
        }
        if (quantity <= 0) {
            throw new IllegalArgumentException(CartErrorCode.INVALID_QUANTITY.getMessage());
        }
        AddReceipt receipt = addReceipt(cartKey(userId), clientRequestId, skuId, quantity);
        return receipt.isCommitted(redisTemplate.opsForValue().get(receipt.key()));
    }

    private AddReceipt addReceipt(String cartKey, String clientRequestId, Long skuId, Integer quantity) {
        if (clientRequestId == null || !ADD_REQUEST_ID.matcher(clientRequestId).matches()) {
            throw new IllegalArgumentException("加购请求标识格式无效");
        }
        return new AddReceipt(cartKey + ":add:" + clientRequestId, skuId + ":" + quantity);
    }

    @Override
    public void updateQuantity(Long userId, Long skuId, int quantity) {
        if (quantity < 0) {
            throw new BusinessException(CartErrorCode.INVALID_QUANTITY);
        }
        changeQuantity(userId, skuId, current -> quantity);
    }

    @Override
    public void adjustQuantity(Long userId, Long skuId, int delta) {
        if (delta != 1 && delta != -1) throw new BusinessException(CartErrorCode.INVALID_QUANTITY);
        changeQuantity(userId, skuId, current -> Math.max(1, addQuantity(current, delta)));
    }

    private void changeQuantity(Long userId, Long skuId, java.util.function.IntUnaryOperator change) {
        String key = cartKey(userId);
        String field = String.valueOf(skuId);

        try {
            updateCartAtomically(key, field, item -> {
                if (item == null) throw new BusinessException(CartErrorCode.CART_ITEM_NOT_FOUND);
                int current = item.getQuantity() == null ? 0 : item.getQuantity();
                int quantity = change.applyAsInt(current);
                if (quantity == 0) return null;
                item.setAddedCount(addedCount(item) + Math.max(0, quantity - current));
                item.setQuantity(quantity);
                return item;
            });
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
        Map<Long, SkuBatchVO> snapshots = skuIds.isEmpty() ? Map.of() : loadSnapshots(skuIds).orElseGet(Map::of);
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

    private void updateCartAtomically(String key, String field, UnaryOperator<CartItem> update)
            throws JsonProcessingException {
        updateCartAtomically(key, field, update, null);
    }

    private boolean updateCartAtomically(String key, String field, UnaryOperator<CartItem> update, AddReceipt receipt)
            throws JsonProcessingException {
        for (int attempt = 0; attempt < MAX_TRANSACTION_ATTEMPTS; attempt++) {
            Boolean applied;
            try {
                applied = redisTemplate.execute(new SessionCallback<Boolean>() {
                    @Override
                    public <K, V> Boolean execute(RedisOperations<K, V> operations) {
                        @SuppressWarnings("unchecked")
                        RedisOperations<String, String> cart = (RedisOperations<String, String>) operations;
                        if (receipt == null) cart.watch(key);
                        else cart.watch(List.of(key, receipt.key()));

                        boolean started = false;
                        try {
                            if (receipt != null && receipt.isCommitted(cart.opsForValue().get(receipt.key()))) {
                                cart.unwatch();
                                return false;
                            }
                            var items = cart.opsForHash();
                            CartItem updated = update.apply(deserialize(items.get(key, field)));
                            String serialized = updated == null ? null : serialize(updated);
                            started = true;
                            cart.multi();
                            if (serialized == null) {
                                items.delete(key, field);
                            } else {
                                items.put(key, field, serialized);
                                cart.expire(key, CART_TTL_DAYS, TimeUnit.DAYS);
                            }
                            if (receipt != null) {
                                cart.opsForValue().set(receipt.key(), receipt.fingerprint(),
                                        ADD_REQUEST_TTL_HOURS, TimeUnit.HOURS);
                            }
                        } catch (RuntimeException failure) {
                            abortCartUpdate(cart, started, failure);
                            throw failure;
                        }
                        // RedisTemplate returns an empty list when a watched key changed.
                        return cart.exec().isEmpty() ? null : true;
                    }
                });
            } catch (CartSerializationException e) {
                throw (JsonProcessingException) e.getCause();
            }
            if (applied != null) return applied;
        }
        throw new IllegalStateException("Cart changed repeatedly while updating. Retry the request.");
    }

    private record AddReceipt(String key, String fingerprint) {
        private boolean isCommitted(String stored) {
            if (stored == null) return false;
            if (!fingerprint.equals(stored)) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "加购请求标识已用于其他商品规格或数量");
            }
            return true;
        }
    }

    private CartItem deserialize(Object raw) {
        if (raw == null) return null;
        try {
            return objectMapper.readValue(raw.toString(), CartItem.class);
        } catch (JsonProcessingException ignored) {
            return null;
        }
    }

    private long addedCount(CartItem item) {
        return Objects.requireNonNullElse(item.getAddedCount(), 0L);
    }

    @Override
    public void removePurchased(Long userId, Long orderId, List<CheckoutCartLine> lines) {
        String key = cartKey(userId);
        String receipt = key + ":checkout:" + orderId;
        for (int attempt = 0; attempt < MAX_TRANSACTION_ATTEMPTS; attempt++) {
            Boolean committed = redisTemplate.execute(new SessionCallback<Boolean>() {
                @Override
                public <K, V> Boolean execute(RedisOperations<K, V> operations) {
                    @SuppressWarnings("unchecked")
                    RedisOperations<String, String> cart = (RedisOperations<String, String>) operations;
                    cart.watch(List.of(key, receipt));
                    boolean started = false;
                    try {
                        if (Boolean.TRUE.equals(cart.hasKey(receipt))) {
                            cart.unwatch();
                            return true;
                        }
                        var items = cart.<String, String>opsForHash();
                        Map<String, String> changes = new LinkedHashMap<>();
                        for (CheckoutCartLine line : lines) {
                            String field = line.skuId().toString();
                            CartItem item = deserialize(items.get(key, field));
                            if (item == null || item.getQuantity() == null || item.getQuantity() <= 0
                                    || !line.lineId().equals(Objects.requireNonNullElse(item.getLineId(), ""))) continue;
                            long laterAdded = Math.max(0, addedCount(item) - line.addedCount());
                            long purchased = Math.min(line.quantity(), Math.max(0, item.getQuantity() - laterAdded));
                            if (purchased == 0) continue;
                            item.setQuantity(item.getQuantity() - (int) purchased);
                            changes.put(field, item.getQuantity() == 0 ? null : serialize(item));
                        }
                        started = true;
                        cart.multi();
                        changes.forEach((field, updated) -> {
                            if (updated == null) items.delete(key, field);
                            else items.put(key, field, updated);
                        });
                        cart.opsForValue().set(receipt, "true");
                    } catch (RuntimeException failure) {
                        abortCartUpdate(cart, started, failure);
                        throw failure;
                    }
                    // Even a no-op cleanup queues the receipt. An empty EXEC means WATCH failed.
                    return !cart.exec().isEmpty();
                }
            });
            if (Boolean.TRUE.equals(committed)) return;
        }
        throw new IllegalStateException("Cart changed repeatedly during checkout cleanup. Retry the request.");
    }

    private static void abortCartUpdate(RedisOperations<String, String> cart, boolean started, RuntimeException failure) {
        try {
            if (started) cart.discard();
            else cart.unwatch();
        } catch (RuntimeException cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
    }

    private String serialize(CartItem item) {
        try {
            return objectMapper.writeValueAsString(item);
        } catch (JsonProcessingException e) {
            throw new CartSerializationException(e);
        }
    }

    private static class CartSerializationException extends RuntimeException {
        private CartSerializationException(JsonProcessingException cause) {
            super(cause);
        }
    }

    private Optional<Map<Long, SkuBatchVO>> loadSnapshots(List<Long> skuIds) {
        try {
            var result = productClient.getSkus(skuIds);
            if (result != null && result.getCode() == 200 && result.getData() != null) {
                Map<Long, SkuBatchVO> snapshots = new HashMap<>();
                for (SkuBatchVO sku : result.getData()) {
                    if (sku != null && sku.getSkuId() != null) snapshots.put(sku.getSkuId(), sku);
                }
                return Optional.of(snapshots);
            }
        } catch (RuntimeException ignored) {
            // Previously saved cart rows remain readable when the catalog is temporarily unavailable.
        }
        return Optional.empty();
    }

    private void applySnapshot(CartItem item, SkuBatchVO sku) {
        if (sku == null) return;
        item.setSpuId(sku.getSpuId());
        item.setMerchantId(sku.getMerchantId());
        if (item.getName() == null || item.getName().isBlank()) {
            String skuName = sku.getSkuName();
            item.setName(skuName == null || skuName.isBlank() ? sku.getSpuName() : skuName);
        }
        if (item.getImage() == null || item.getImage().isBlank()) item.setImage(sku.getImage());
        item.setPrice(sku.getPrice());
    }

    @Override
    public void toggleCheck(Long userId, Long skuId) {
        updateChecked(userId, skuId, null);
    }

    @Override
    public void setChecked(Long userId, Long skuId, boolean checked) {
        updateChecked(userId, skuId, checked);
    }

    private void updateChecked(Long userId, Long skuId, Boolean checked) {
        String key = cartKey(userId);
        String field = String.valueOf(skuId);
        try {
            updateCartAtomically(key, field, item -> {
                if (item == null) throw new BusinessException(CartErrorCode.CART_ITEM_NOT_FOUND);
                item.setChecked(checked == null ? !Boolean.TRUE.equals(item.getChecked()) : checked);
                return item;
            });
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
                CartItem anonymousItem = deserialize(entry.getValue());
                if (anonymousItem != null) {
                    anonymousItem.setLineId(UUID.randomUUID().toString());
                    anonymousItem.setAddedCount(0L);
                    mergedEntries.put(field, serialize(anonymousItem));
                }
                continue;
            }
            try {
                CartItem anonymousItem = objectMapper.readValue(entry.getValue().toString(), CartItem.class);
                CartItem userItem = objectMapper.readValue(currentValue.toString(), CartItem.class);
                userItem.setQuantity(addQuantity(userItem.getQuantity(), anonymousItem.getQuantity()));
                userItem.setAddedCount(addedCount(userItem) + anonymousItem.getQuantity());
                mergedEntries.put(field, objectMapper.writeValueAsString(userItem));
            } catch (JsonProcessingException ignored) {
                // Keep the user cart entry if a legacy anonymous entry cannot be decoded.
            }
        }
        return mergedEntries;
    }
}
