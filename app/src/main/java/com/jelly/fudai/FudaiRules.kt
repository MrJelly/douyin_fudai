package com.jelly.fudai

internal object FudaiRules {
    private val shoppingButtons = setOf(
        "去完成", "去加入", "立即加入", "加入", "加入购物粉丝团",
        "加入购物粉丝团并关注主播", "加入并关注主播", "加入并关注",
        "一键加入并关注", "去关注", "关注主播", "立即关注"
    )

    fun shoppingTask(text: String) =
        (text.contains("购物粉丝团") || text.contains("店铺粉丝团")) &&
            !text.contains("加入粉丝团") && !text.contains("抖币") &&
            !text.contains("支付") && !text.contains("钻石")

    fun shoppingButton(label: String, page: String) =
        label in shoppingButtons && shoppingTask(page) &&
            (!label.contains("关注") || page.contains("关注主播") || page.contains("并关注"))

    private val couponActions = setOf(
        "立即领券", "一键领券", "立即领取优惠券", "领取优惠券", "领券购买",
        "领券下单", "领券并使用", "领券去使用", "一键领取", "立即领取", "开心收下",
        "开心领取", "收下优惠券", "领券", "全部领取"
    )

    fun couponPopup(page: String, labels: List<String>): Boolean {
        val action = labels.any { it in couponActions }
        val offer = page.contains("优惠券") || page.contains("无门槛") ||
            page.contains("专属券") || page.contains("满减券") || page.contains("抵扣券") ||
            page.contains("限时券") || page.contains("红包券") || page.contains("券包")
        return (offer && action) || (page.contains("开心收下") && page.contains("券")) ||
            labels.any { it == "立即领券" || it == "一键领券" || it == "领取优惠券" } ||
            (page.contains("领券") && (page.contains("有效期") || page.contains("限时领取")))
    }
}
