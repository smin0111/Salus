package com.salus.healthytable.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.LocalDate;

@Entity
@Table(name = "recipe_cooking_feedback")
@Getter
@Setter
public class RecipeCookingFeedback {
    @Id
    @Column(name = "message_id")
    private Long messageId;

    @Column(name = "reply_message_id")
    private Long replyMessageId;

    @Column(name = "card_id", nullable = false)
    private Long cardId;

    @Column(name = "cooked_on")
    private LocalDate cookedOn;

    @Column(name = "cooked_servings")
    private Integer cookedServings;

    @Column(nullable = false)
    private boolean preferred;

    @Column(nullable = false)
    private boolean confirmed;

    @Column(nullable = false, length = 60)
    private String ingredient;

    @Column(nullable = false, precision = 8, scale = 2)
    private BigDecimal amount;

    @Column(nullable = false, length = 12)
    private String unit;

    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(name = "quantity_operation", nullable = false, length = 16)
    private QuantityOperation quantityOperation = QuantityOperation.ADD;

    public enum QuantityOperation { ADD, ADD_MORE, SET_AMOUNT }
}
