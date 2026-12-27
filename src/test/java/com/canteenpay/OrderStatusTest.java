package com.canteenpay;

import com.canteenpay.entity.Order;
import com.canteenpay.entity.OrderStatus;
import com.canteenpay.entity.Role;
import com.canteenpay.entity.User;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OrderStatusTest {

    private Order newCreatedOrder() {
        User owner = new User("Test Student", "test@college.edu", "hashed-pw", Role.USER);
        return new Order(owner, 5000L);
    }

    @Test
    void allowedTransitionsSucceed() {
        Order paidOrder = newCreatedOrder();
        paidOrder.changeStatus(OrderStatus.PAID);
        assertThat(paidOrder.getStatus()).isEqualTo(OrderStatus.PAID);

        paidOrder.changeStatus(OrderStatus.REFUNDED);
        assertThat(paidOrder.getStatus()).isEqualTo(OrderStatus.REFUNDED);

        Order failedOrder = newCreatedOrder();
        failedOrder.changeStatus(OrderStatus.FAILED);
        assertThat(failedOrder.getStatus()).isEqualTo(OrderStatus.FAILED);

        Order cancelledOrder = newCreatedOrder();
        cancelledOrder.changeStatus(OrderStatus.CANCELLED);
        assertThat(cancelledOrder.getStatus()).isEqualTo(OrderStatus.CANCELLED);
    }

    @Test
    void paidOrderCannotBecomeFailedOrCreatedOrCancelled() {
        Order order = newCreatedOrder();
        order.changeStatus(OrderStatus.PAID);

        assertThat(OrderStatus.PAID.canTransitionTo(OrderStatus.FAILED)).isFalse();
        assertThat(OrderStatus.PAID.canTransitionTo(OrderStatus.CREATED)).isFalse();
        assertThat(OrderStatus.PAID.canTransitionTo(OrderStatus.CANCELLED)).isFalse();
        assertThat(OrderStatus.PAID.canTransitionTo(OrderStatus.PAID)).isFalse();

        assertThatThrownBy(() -> order.changeStatus(OrderStatus.FAILED))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> order.changeStatus(OrderStatus.CREATED))
            .isInstanceOf(IllegalStateException.class);
        assertThat(order.getStatus()).isEqualTo(OrderStatus.PAID);
    }

    @Test
    void terminalStatesAllowNoTransitions() {
        for (OrderStatus terminal : new OrderStatus[]{OrderStatus.FAILED, OrderStatus.CANCELLED, OrderStatus.REFUNDED}) {
            for (OrderStatus target : OrderStatus.values()) {
                assertThat(terminal.canTransitionTo(target)).isFalse();
            }
        }
    }
}
