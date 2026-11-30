package com.debeziumdemo.serviceproduct.service;

import com.debeziumdemo.serviceproduct.domain.model.OrderLine;
import com.debeziumdemo.serviceproduct.domain.model.ProcessedEvent;
import com.debeziumdemo.serviceproduct.domain.model.ProductStatus;
import com.debeziumdemo.serviceproduct.domain.model.TestProduct;
import com.debeziumdemo.serviceproduct.domain.repository.ProcessedEventRepository;
import com.debeziumdemo.serviceproduct.domain.repository.TestProductRepository;
import com.debeziumdemo.serviceproduct.domain.state.ProductState;
import com.debeziumdemo.serviceproduct.domain.state.ProductStateFactory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

@Service
@Slf4j
@RequiredArgsConstructor
public class ProductService {
    static final String ORDER_CREATED = "ORDER_CREATED";

    private final TestProductRepository productRepository;
    private final ProcessedEventRepository processedEventRepository;
    private final ProductStateFactory stateFactory;

    public List<TestProduct> getProductList() {
        return productRepository.findAll();
    }

    public TestProduct getProduct(Long productId) {
        return productRepository.findById(productId)
                .orElseThrow(() -> new IllegalArgumentException("Product not found: " + productId));
    }

    public List<TestProduct> getProductsByIds(List<Long> ids) {
        return productRepository.findAllById(ids);
    }

    /**
     * 處理 ORDER_CREATED：整張訂單的扣庫存與「事件已處理」紀錄在同一個交易。
     * <ul>
     *   <li>重複送達的事件直接略過，不會重複扣庫存</li>
     *   <li>庫存不足、已售完等業務拒絕只略過該項目（重送也不會變成功）</li>
     *   <li>其他錯誤（例如樂觀鎖衝突）往外丟，整筆交易回滾、由 Kafka 重送整個事件；
     *       因為已扣的項目一起回滾，重送時不會重複扣</li>
     * </ul>
     *
     * @return 這次有實際處理回傳 true；重複事件回傳 false
     */
    @Transactional
    public boolean applyOrderCreated(String eventId, List<OrderLine> lines) {
        if (processedEventRepository.existsById(eventId)) {
            log.info("略過重複事件：eventId={}", eventId);
            return false;
        }

        for (OrderLine line : lines) {
            decreaseStock(line);
        }

        processedEventRepository.save(ProcessedEvent.builder()
                .eventId(eventId)
                .eventType(ORDER_CREATED)
                .build());
        return true;
    }

    private void decreaseStock(OrderLine line) {
        Optional<TestProduct> found = productRepository.findById(line.productId());
        if (found.isEmpty()) {
            // 商品不存在，重送也不會成功，記錄後略過
            log.warn("扣庫存失敗，商品不存在：productId={}", line.productId());
            return;
        }
        TestProduct product = found.get();

        ProductState state = stateFactory.of(product.getStatus());
        try {
            ProductStatus next = state.decreaseStock(product, line.quantity());
            product.setStatus(next);
        } catch (IllegalStateException | UnsupportedOperationException ex) {
            // 業務規則拒絕（庫存不足、狀態不允許），只略過這個項目
            log.info("扣庫存失敗 productId={}, qty={}, msg={}",
                    line.productId(), line.quantity(), ex.getMessage());
            return;
        }

        productRepository.save(product);
        log.info("扣庫存完成：productId={}, qty={}, remain={}, status={}",
                line.productId(), line.quantity(), product.getStock(), product.getStatus());
    }
}
