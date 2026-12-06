package com.awe.apex.quant.market;

import com.awe.apex.quant.domain.dto.MarketBriefingResp;
import com.awe.apex.quant.domain.dto.MarketEmotionResp;
import com.awe.apex.quant.domain.dto.MarketHotThemeItem;
import com.awe.apex.quant.domain.dto.MarketTipItem;
import com.awe.apex.quant.domain.entity.LimitUpPool;
import com.awe.apex.quant.domain.entity.SectorConstituent;
import com.awe.apex.quant.domain.entity.StockBasic;
import com.awe.apex.quant.mapper.LimitUpPoolMapper;
import com.awe.apex.quant.mapper.SectorConstituentMapper;
import com.awe.apex.quant.mapper.StockBasicMapper;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MainlineInsightAssemblerTest {

    private static final LocalDate TODAY = LocalDate.of(2026, 12, 4);
    private static final LocalDate PREV = LocalDate.of(2026, 12, 3);

    @Test
    void shouldClassifyThemeStatusByTodayAndPriorStrength() {
        assertEquals(MainlineInsightAssembler.STATUS_START,
                MainlineInsightAssembler.resolveThemeStatus(bd("2.5"), bd("3.0"), null));
        assertEquals(MainlineInsightAssembler.STATUS_STRENGTHEN,
                MainlineInsightAssembler.resolveThemeStatus(bd("1.5"), bd("8.0"), null));
        assertEquals(MainlineInsightAssembler.STATUS_DIVERGE,
                MainlineInsightAssembler.resolveThemeStatus(bd("-3.88"), bd("6.0"), null));
        assertEquals(MainlineInsightAssembler.STATUS_RETREAT,
                MainlineInsightAssembler.resolveThemeStatus(bd("-1.2"), bd("-4.0"), null));
        assertEquals(MainlineInsightAssembler.STATUS_FLAT,
                MainlineInsightAssembler.resolveThemeStatus(bd("0.1"), bd("2.0"), null));
        assertEquals(MainlineInsightAssembler.STATUS_DIVERGE,
                MainlineInsightAssembler.resolveThemeStatus(bd("-1.0"), null, bd("3.0")));
        assertNull(MainlineInsightAssembler.resolveThemeStatus(null, bd("3.0"), null));
    }

    @Test
    void shouldResolveEmotionStageInPriorityOrder() {
        MainlineInsightAssembler assembler = new MainlineInsightAssembler();

        assertEquals(MainlineInsightAssembler.STAGE_FREEZE, stageOf(assembler, 25, 5, null, "1.0", 3));
        assertEquals(MainlineInsightAssembler.STAGE_EBB, stageOf(assembler, 60, 5, "45", "1.0", 4));
        assertEquals(MainlineInsightAssembler.STAGE_EBB, stageOf(assembler, 60, 5, "20", "-0.8", 4));
        assertEquals(MainlineInsightAssembler.STAGE_CLIMAX, stageOf(assembler, 120, 2, "15", "4.0", 7));
        assertEquals(MainlineInsightAssembler.STAGE_FERMENT, stageOf(assembler, 70, 3, "20", "2.5", 4));
        assertEquals(MainlineInsightAssembler.STAGE_REPAIR, stageOf(assembler, 50, 3, "25", "0.6", 3));
    }

    @Test
    void shouldComputeEmotionFromPoolsAndAttachThemeLeaderAndTips() {
        MainlineInsightAssembler assembler = new MainlineInsightAssembler();
        LimitUpPoolMapper poolMapper = mock(LimitUpPoolMapper.class);
        SectorConstituentMapper constituentMapper = mock(SectorConstituentMapper.class);
        StockBasicMapper stockBasicMapper = mock(StockBasicMapper.class);
        ReflectionTestUtils.setField(assembler, "limitUpPoolMapper", poolMapper);
        ReflectionTestUtils.setField(assembler, "sectorConstituentMapper", constituentMapper);
        ReflectionTestUtils.setField(assembler, "stockBasicMapper", stockBasicMapper);

        when(poolMapper.selectOne(any(), eq(false)))
                .thenReturn(LimitUpPool.builder().tradeDate(TODAY).build(),
                        LimitUpPool.builder().tradeDate(PREV).build());
        // 今日：600001 晋级 3 板（09:31 封），600002 首板（10:05 封）；昨日：600001 2 板、600003 首板
        when(poolMapper.selectList(any())).thenReturn(
                List.of(pool("600001", "龙一", 3, "093100"), pool("600002", "跟风", 1, "100500")),
                List.of(pool("600001", "龙一", 2, "093000"), pool("600003", "断板", 1, "094000")));
        when(stockBasicMapper.selectList(any())).thenReturn(List.of(
                StockBasic.builder().code("600001").pctChg(bd("10.00")).build(),
                StockBasic.builder().code("600003").pctChg(bd("-4.00")).build()));
        when(constituentMapper.selectOne(any(), eq(false)))
                .thenReturn(SectorConstituent.builder().tradeDate(TODAY).build());
        when(constituentMapper.selectList(any())).thenReturn(List.of(
                member("BK1", "600001", "龙一", "10.00"),
                member("BK1", "600002", "跟风", "10.00"),
                member("BK1", "600004", "补涨", "3.00")));

        MarketHotThemeItem theme = MarketHotThemeItem.builder()
                .code("BK1").name("军民融合").boardType("CONCEPT")
                .pctChg(bd("1.80")).pctChg5d(bd("9.00"))
                .build();
        MarketBriefingResp resp = MarketBriefingResp.builder()
                .limitUpCount(60)
                .limitDownCount(4)
                .hotThemeItems(new ArrayList<>(List.of(theme)))
                .tips(List.of(
                        MarketTipItem.builder().level("info").text("今日关注主线：军民融合").build(),
                        MarketTipItem.builder().level("danger").text("主要指数明显调整，控制开仓与追高。").build()))
                .build();

        assembler.apply(resp, 20);

        MarketEmotionResp emotion = resp.getEmotion();
        assertEquals(TODAY, emotion.getTradeDate());
        assertEquals(new BigDecimal("25.0"), emotion.getBrokenRate());
        assertEquals(3, emotion.getMaxLianban());
        assertEquals(2, emotion.getPrevLimitUpCount());
        assertEquals(new BigDecimal("3.00"), emotion.getPrevLimitUpAvgPct());
        assertEquals(new BigDecimal("50.0"), emotion.getPromoteRate());
        assertEquals(MainlineInsightAssembler.STAGE_FERMENT, emotion.getStage());

        assertEquals(MainlineInsightAssembler.STATUS_STRENGTHEN, theme.getStatus());
        assertEquals("加强", theme.getStatusLabel());
        assertEquals(2, theme.getLimitUpCount());
        assertEquals("龙一", theme.getLeader().getName());
        assertEquals(3, theme.getLeader().getLianban());

        List<MarketTipItem> tips = resp.getMainlineTips();
        assertEquals(3, tips.size());
        assertEquals(MainlineInsightAssembler.TIP_INDEX, tips.get(0).getCategory());
        assertEquals("主要指数明显调整，控制开仓与追高。", tips.get(0).getText());
        assertEquals(MainlineInsightAssembler.TIP_EMOTION, tips.get(1).getCategory());
        assertTrue(tips.get(1).getText().startsWith("情绪发酵"));
        assertEquals(MainlineInsightAssembler.TIP_THEME, tips.get(2).getCategory());
        assertEquals("军民融合", tips.get(2).getThemeName());
        assertTrue(tips.get(2).getText().contains("板块内涨停2家，龙头龙一3连板"));
    }

    @Test
    void shouldPickOneRepresentativeThemePerStatus() {
        MainlineInsightAssembler assembler = new MainlineInsightAssembler();
        MarketHotThemeItem weak = MarketHotThemeItem.builder().name("物联网").status("DIVERGE")
                .pctChg(bd("-2.40")).pctChg5d(bd("1.00")).build();
        MarketHotThemeItem strong = MarketHotThemeItem.builder().name("军民融合").status("DIVERGE")
                .pctChg(bd("-3.88")).pctChg5d(bd("6.00")).limitUpCount(2).build();
        MarketHotThemeItem flat = MarketHotThemeItem.builder().name("白酒").status("FLAT")
                .pctChg(bd("0.10")).build();

        List<MarketTipItem> tips = assembler.buildMainlineTips(List.of(), null, List.of(weak, strong, flat));

        assertEquals(1, tips.size());
        assertEquals("军民融合", tips.get(0).getThemeName());
        assertEquals("warn", tips.get(0).getLevel());
    }

    private String stageOf(MainlineInsightAssembler assembler, int limitUp, int limitDown, String brokenRate,
                           String prevAvg, int maxLianban) {
        MarketEmotionResp emotion = MarketEmotionResp.builder()
                .limitUpCount(limitUp)
                .limitDownCount(limitDown)
                .brokenRate(brokenRate == null ? null : bd(brokenRate))
                .prevLimitUpAvgPct(bd(prevAvg))
                .maxLianban(maxLianban)
                .build();
        assembler.resolveStage(emotion);
        return emotion.getStage();
    }

    private LimitUpPool pool(String code, String name, int lianban, String firstSeal) {
        return LimitUpPool.builder()
                .code(code)
                .name(name)
                .lianban(lianban)
                .firstSealTime(firstSeal)
                .pctChg(bd("10.00"))
                .build();
    }

    private SectorConstituent member(String sector, String code, String name, String pct) {
        return SectorConstituent.builder()
                .sectorCode(sector)
                .boardType("CONCEPT")
                .stockCode(code)
                .stockName(name)
                .pctChg(bd(pct))
                .tradeDate(TODAY)
                .build();
    }

    private BigDecimal bd(String value) {
        return new BigDecimal(value);
    }
}
