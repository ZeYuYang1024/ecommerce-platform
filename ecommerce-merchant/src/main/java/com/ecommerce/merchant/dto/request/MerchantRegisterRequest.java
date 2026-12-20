package com.ecommerce.merchant.dto.request;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;
import org.hibernate.validator.constraints.CodePointLength;

@Data
public class MerchantRegisterRequest {
    @NotBlank(message = "店铺名称不能为空")
    @CodePointLength(max = 128, message = "店铺名称不能超过 128 个字符")
    private String name;
    @CodePointLength(max = 512, message = "店铺 Logo URL 不能超过 512 个字符")
    private String logo;
    @NotBlank(message = "联系人不能为空")
    @CodePointLength(max = 64, message = "联系人不能超过 64 个字符")
    private String contactName;
    @NotBlank(message = "联系电话不能为空")
    @CodePointLength(max = 20, message = "联系电话不能超过 20 个字符")
    private String contactPhone;
    @NotBlank(message = "营业执照不能为空")
    @CodePointLength(max = 512, message = "营业执照 URL 不能超过 512 个字符")
    private String businessLicense;
}
