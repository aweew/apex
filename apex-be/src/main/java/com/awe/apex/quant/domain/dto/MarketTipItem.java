package com.awe.apex.quant.domain.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 每日操作提示
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class MarketTipItem {

    /**
     * 级别 info / warn / danger
     */
    private String level;

    /**
     * 提示正文
     */
    private String text;

    /**
     * 提示类别 INDEX指数 / EMOTION情绪 / THEME题材，旧数据为空
     */
    private String category;

    /**
     * 关联题材名称，仅题材提示有值
     */
    private String themeName;
}
