package com.debeziumdemo.serviceproduct.domain.state;

import com.debeziumdemo.serviceproduct.domain.model.ProductStatus;
import com.debeziumdemo.serviceproduct.domain.model.TestProduct;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SaleStateTest {

    private final SaleState state = new SaleState();

    private static TestProduct product(int stock) {
        return TestProduct.builder().stock(stock).status(ProductStatus.SALE).build();
    }

    @Test
    @DisplayName("扣完還有庫存：維持 SALE")
    void keepsSaleWhenStockRemains() {
        TestProduct p = product(5);
        assertThat(state.decreaseStock(p, 2)).isEqualTo(ProductStatus.SALE);
        assertThat(p.getStock()).isEqualTo(3);
    }

    @Test
    @DisplayName("剛好扣到 0：轉為 SOLDOUT")
    void becomesSoldOutAtZero() {
        TestProduct p = product(2);
        assertThat(state.decreaseStock(p, 2)).isEqualTo(ProductStatus.SOLDOUT);
        assertThat(p.getStock()).isZero();
    }

    @Test
    @DisplayName("庫存不足：丟出例外且庫存不變")
    void rejectsInsufficientStock() {
        TestProduct p = product(1);
        assertThatThrownBy(() -> state.decreaseStock(p, 2)).isInstanceOf(IllegalStateException.class);
        assertThat(p.getStock()).isEqualTo(1);
    }
}
