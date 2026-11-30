package com.debeziumdemo.serviceproduct.domain.model;

/** ORDER_CREATED 事件裡的一個商品項目 */
public record OrderLine(Long productId, int quantity) {
}
