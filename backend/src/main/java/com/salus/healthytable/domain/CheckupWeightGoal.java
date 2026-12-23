package com.salus.healthytable.domain;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.NoArgsConstructor;

// 개인 비교용이다. 검진 측정값이나 추천 입력으로 사용하지 않는다.
@Entity
@Table(name = "checkup_weight_goals")
@Getter
@NoArgsConstructor
@AllArgsConstructor
public class CheckupWeightGoal {
    @Id @Column(name = "user_id")
    private Long userId;
    @Column(nullable = false)
    private Double weight;
}
