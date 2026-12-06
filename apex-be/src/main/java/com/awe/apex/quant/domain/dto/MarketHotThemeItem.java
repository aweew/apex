package com.awe.apex.quant.domain.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 主线题材项（名称 + 涨幅）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MarketHotThemeItem {

    /**
     * 题材/板块代码
     */
    private String code;

    /**
     * 题材/板块名称
     */
    private String name;

    /**
     * 当日涨跌幅 %
     */
    private BigDecimal pctChg;

    /**
     * 近3日涨跌幅 %
     */
    private BigDecimal pctChg3d;

    /**
     * 近5日涨跌幅 %
     */
    private BigDecimal pctChg5d;

    /**
     * 板块类型 INDUSTRY/CONCEPT/THEME
     */
    private String boardType;

    /**
     * 板块行情交易日
     */
    private LocalDate tradeDate;

    /**
     * 板块行情同步时间
     */
    private LocalDateTime syncedAt;

    /**
     * 题材状态 STRENGTHEN加强 / START新启动 / DIVERGE分歧 / RETREAT退潮 / FLAT震荡
     */
    private String status;

    /**
     * 题材状态展示名
     */
    private String statusLabel;

    /**
     * 板块内今日涨停家数，成分股未同步时为空
     */
    private Integer limitUpCount;

    /**
     * 板块龙头：连板最高的涨停股，无涨停时取涨幅最大的成分股
     */
    private MarketThemeStockItem leader;

    /**
     * 板块内涨停股（连板高的在前，最多 5 只）
     */
    private List<MarketThemeStockItem> limitUpStocks;

    /**
     * 当前用户在该板块内的持仓和自选
     */
    private List<MarketThemeStockItem> myStocks;
}
