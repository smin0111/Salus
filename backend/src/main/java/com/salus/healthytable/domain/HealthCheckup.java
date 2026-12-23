package com.salus.healthytable.domain;

import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Objects;

/**
 * 사용자가 입력한 건강검진 결과 한 건을 저장하는 엔티티입니다(health_checkups 테이블).
 * 수치는 입력하지 않을 수 있으므로 모두 null을 허용하는 래퍼 타입(Integer, Double)을 사용합니다.
 */
@Entity
@Table(name = "health_checkups")
@Data
@NoArgsConstructor
@AllArgsConstructor
public class HealthCheckup {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_id", nullable = false)
    private Long userId;

    @JsonIgnore
    @Column(name = "client_request_id", length = 36)
    private String clientRequestId;

    @Column(name = "checkup_date", nullable = false)
    private LocalDate checkupDate;

    // 키(cm), 몸무게(kg), 체질량지수(BMI)
    private Double height;
    private Double weight;
    private Double bmi;

    // 수축기 혈압(mmHg)
    @Column(name = "systolic_bp")
    private Integer systolicBp;

    // 이완기 혈압(mmHg)
    @Column(name = "diastolic_bp")
    private Integer diastolicBp;

    // 공복 혈당(mg/dL)
    @Column(name = "fasting_glucose")
    private Integer fastingGlucose;

    // 총 콜레스테롤(mg/dL)
    @Column(name = "total_cholesterol")
    private Integer totalCholesterol;

    // HDL/LDL 콜레스테롤, 중성지방, 간 수치(AST/ALT)
    private Integer hdl;
    private Integer ldl;
    private Integer triglyceride;
    private Integer ast;
    private Integer alt;

    @Column(name = "created_at")
    private LocalDateTime createdAt = LocalDateTime.now();

    @Version
    private long version;

    public void copyMeasurements(HealthCheckup source) {
        checkupDate = source.checkupDate;
        height = source.height;
        weight = source.weight;
        bmi = source.bmi;
        systolicBp = source.systolicBp;
        diastolicBp = source.diastolicBp;
        fastingGlucose = source.fastingGlucose;
        totalCholesterol = source.totalCholesterol;
        hdl = source.hdl;
        ldl = source.ldl;
        triglyceride = source.triglyceride;
        ast = source.ast;
        alt = source.alt;
    }

    public boolean hasSameMeasurements(HealthCheckup other) {
        return Objects.equals(checkupDate, other.checkupDate)
                && Objects.equals(height, other.height)
                && Objects.equals(weight, other.weight)
                && Objects.equals(bmi, other.bmi)
                && Objects.equals(systolicBp, other.systolicBp)
                && Objects.equals(diastolicBp, other.diastolicBp)
                && Objects.equals(fastingGlucose, other.fastingGlucose)
                && Objects.equals(totalCholesterol, other.totalCholesterol)
                && Objects.equals(hdl, other.hdl)
                && Objects.equals(ldl, other.ldl)
                && Objects.equals(triglyceride, other.triglyceride)
                && Objects.equals(ast, other.ast)
                && Objects.equals(alt, other.alt);
    }
}
