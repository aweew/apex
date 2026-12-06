package com.awe.apex.quant.domain.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;

/**
 * 主线题材内的个股（龙头、涨停股、我的持仓或自选）
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MarketThemeStockItem {

    /**
     * 股票代码
     */
    private String code;

    /**
     * 股票名称
     */
    private String name;

    /**
     * 涨跌幅 %
     */
    private BigDecimal pctChg;

    /**
     * 连板数，未涨停为空
     */
    private Integer lianban;

    /**
     * 与当前用户的关系 HOLDING持仓 / WATCHLIST自选，市场数据为空
     */
    private String relation;
}
