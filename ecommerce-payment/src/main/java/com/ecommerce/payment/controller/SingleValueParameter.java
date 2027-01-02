package com.ecommerce.payment.controller;

import jakarta.servlet.http.HttpServletRequest;

final class SingleValueParameter {

    private SingleValueParameter() {
    }

    static boolean isRepeated(HttpServletRequest request, String name) {
        // Spring falls back to name[] only when name is absent. Count both even when values are empty.
        return valueCount(request, name) + valueCount(request, name + "[]") > 1;
    }

    private static int valueCount(HttpServletRequest request, String name) {
        String[] values = request.getParameterValues(name);
        return values == null ? 0 : values.length;
    }
}
