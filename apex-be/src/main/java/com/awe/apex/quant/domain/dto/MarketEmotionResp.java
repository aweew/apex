package com.awe.apex.quant.domain.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * 短线情绪快照（涨跌停、炸板、连板高度、昨涨停溢价）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MarketEmotionResp {

    /**
     * 涨停池交易日
     */
    private LocalDate tradeDate;

    /**
     * 涨停家数（实时优先）
     */
    private Integer limitUpCount;

    /**
     * 跌停家数
     */
    private Integer limitDownCount;

    /**
     * 炸板家数（盘中曾涨停、当前未封住），仅实时可得
     */
    private Integer brokenCount;

    /**
     * 炸板率 %：炸板 /（涨停 + 炸板）
     */
    private BigDecimal brokenRate;

    /**
     * 最高连板高度
     */
    private Integer maxLianban;

    /**
     * 前一交易日涨停家数
     */
    private Integer prevLimitUpCount;

    /**
     * 昨日涨停股今日平均涨跌幅 %
     */
    private BigDecimal prevLimitUpAvgPct;

    /**
     * 昨日涨停今日继续晋级的比例 %
     */
    private BigDecimal promoteRate;

    /**
     * 情绪阶段 FREEZE冰点 / REPAIR修复 / FERMENT发酵 / CLIMAX高潮 / EBB退潮
     */
    private String stage;

    /**
     * 情绪阶段展示名
     */
    private String stageLabel;

    /**
     * 阶段判定依据
     */
    private String stageReason;
}
