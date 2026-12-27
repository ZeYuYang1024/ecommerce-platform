package com.ecommerce.coupon.checkout;

import com.ecommerce.common.checkout.CheckoutV2;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
@RequiredArgsConstructor
public class CheckoutAuth {
    private final Environment env;

    private String single(HttpServletRequest request,String header) {
        var values = request.getHeaders(header);
        if (values.hasMoreElements()) {
            String value = values.nextElement();
            if (!values.hasMoreElements() && !value.isBlank() && !value.contains(",")) return value;
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    void require(HttpServletRequest request,String operation) {
        String secret = env.getProperty("checkout.v2.tokens.order-coupon-" + operation);
        if (!CheckoutV2.authorized(secret,single(request,CheckoutV2.TOKEN))) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    public String generation(HttpServletRequest request) {
        require(request,"legacy");
        return single(request,"X-Checkout-Generation");
    }
}
