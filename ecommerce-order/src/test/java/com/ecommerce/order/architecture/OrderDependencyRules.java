package com.ecommerce.order.architecture;

import org.apache.ibatis.annotations.Mapper;
import org.springframework.cloud.openfeign.FeignClient;
import org.springframework.core.type.classreading.SimpleMetadataReaderFactory;

import java.io.IOException;
import java.util.Set;

final class OrderDependencyRules {
    private static final String ORDER = "com/ecommerce/order/";
    private static final String BASE_MAPPER = "com/baomidou/mybatisplus/core/mapper/BaseMapper";
    private static final Set<String> SQL_ANNOTATIONS =
            Set.of(
                    "Select",
                    "Insert",
                    "Update",
                    "Delete",
                    "SelectProvider",
                    "InsertProvider",
                    "UpdateProvider",
                    "DeleteProvider");
    private static final Set<String> BUSINESS =
            Set.of(
                    "query",
                    "internalapi",
                    "checkout",
                    "lifecycle",
                    "aftersale",
                    "fulfillment",
                    "outboxoperations",
                    "service",
                    "outbox");
    private static final Set<String> WRITES =
            Set.of(
                    "checkout",
                    "lifecycle",
                    "aftersale",
                    "fulfillment",
                    "outboxoperations",
                    "service",
                    "outbox");

    private final SimpleMetadataReaderFactory metadata;

    OrderDependencyRules(SimpleMetadataReaderFactory metadata) {
        this.metadata = metadata;
    }

    boolean forbidden(String source, String reference) throws IOException {
        String from = area(source);
        String to = area(reference);
        if (BUSINESS.contains(from) && Set.of("controller", "consumer").contains(to)) return true;
        if (Set.of("query", "internalapi").contains(from)
                && WRITES.contains(to)
                && !reference.startsWith(ORDER + "lifecycle/policy/")) return true;
        if (from.equals("checkout") && reference.startsWith("org/apache/rocketmq/")) return true;
        if (from.equals("outbox") && to.equals("outboxoperations")) return true;
        return Set.of("controller", "consumer").contains(from) && infrastructurePort(reference);
    }

    boolean infrastructurePort(String reference) throws IOException {
        if (reference.equals(BASE_MAPPER)) return true;
        // Only the application dependencies can define Feign clients or MyBatis mapper ports.
        // JDK classes are resolved separately and need not be read from class resources.
        if (reference.startsWith("java/")) return false;
        var type = metadata.getMetadataReader(reference.replace('/', '.')).getAnnotationMetadata();
        if (type.isAnnotated(Mapper.class.getName())
                || type.isAnnotated(FeignClient.class.getName())) return true;
        if (type.isInterface()
                && (reference.startsWith(ORDER + "mapper/")
                        || SQL_ANNOTATIONS.stream()
                                .anyMatch(
                                        name ->
                                                type.hasAnnotatedMethods(
                                                        "org.apache.ibatis.annotations." + name))))
            return true;
        for (String parent : type.getInterfaceNames()) {
            if (infrastructurePort(parent.replace('.', '/'))) return true;
        }
        return false;
    }

    private String area(String type) {
        if (!type.startsWith(ORDER)) return "";
        int slash = type.indexOf('/', ORDER.length());
        return slash < 0 ? "" : type.substring(ORDER.length(), slash);
    }
}
