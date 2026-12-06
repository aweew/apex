package com.awe.apex.quant.service.impl;

import cn.hutool.core.collection.CollUtil;
import com.awe.apex.common.util.StringUtils;
import com.awe.apex.quant.domain.bo.DashboardCommandContextBO;
import com.awe.apex.quant.domain.dto.CommandDirectionItemResp;
import com.awe.apex.quant.domain.dto.CommandWatchConditionResp;
import com.awe.apex.quant.domain.dto.DashboardCommandResp;
import com.awe.apex.quant.domain.dto.DecisionItemResp;
import com.awe.apex.quant.domain.dto.DecisionTodayResp;
import com.awe.apex.quant.domain.dto.MarketBriefingResp;
import com.awe.apex.quant.domain.dto.MarketForecastDirectionResp;
import com.awe.apex.quant.domain.dto.MarketForecastResp;
import com.awe.apex.quant.domain.dto.MarketHotThemeItem;
import com.awe.apex.quant.domain.dto.MarketIndexItem;
import com.awe.apex.quant.domain.dto.MorningBriefingResp;
import com.awe.apex.quant.domain.dto.ObservePoolResp;
import com.awe.apex.quant.domain.dto.OvernightMarketQuote;
import com.awe.apex.quant.domain.dto.OperationGuideItemResp;
import com.awe.apex.quant.domain.dto.PreMarketSummaryResp;
import com.awe.apex.quant.domain.dto.TodayOperationGuideResp;
import com.awe.apex.quant.domain.enums.DashboardCommandPhaseEnum;
import com.awe.apex.quant.domain.enums.DashboardCommandStatusEnum;
import com.awe.apex.quant.domain.enums.OperationGuideCodeEnum;
import com.awe.apex.quant.domain.enums.OperationGuideStatusEnum;
import com.awe.apex.quant.domain.enums.OperationTargetTypeEnum;
import com.awe.apex.quant.market.TradingCalendar;
import com.awe.apex.quant.service.IDashboardCommandService;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 看板盘前指挥规则服务实现。
 */
@Service
public class DashboardCommandServiceImpl implements IDashboardCommandService {

    private static final LocalTime SESSION_START = LocalTime.of(9, 30);
    private static final LocalTime SESSION_END = LocalTime.of(15, 0);
    private static final long INTRADAY_MARKET_DATA_MAX_AGE_MINUTES = 5L;
    private static final long INTRADAY_THEME_DATA_MAX_AGE_MINUTES = 15L;
    private static final DateTimeFormatter TIME_FORMATTER = DateTimeFormatter.ofPattern("HH:mm");
    private static final BigDecimal ASIA_WEAK_THRESHOLD = new BigDecimal("-1.00");
    private static final BigDecimal OVERNIGHT_WEAK_THRESHOLD = new BigDecimal("-0.50");
    private static final BigDecimal OVERNIGHT_STRONG_THRESHOLD = new BigDecimal("0.50");

    /**
     * 根据已有市场和用户数据生成盘前总结与今日操作指引。
     *
     * @param context 指挥规则计算上下文
     * @return 盘前总结与今日操作指引
     */
    @Override
    public DashboardCommandResp build(DashboardCommandContextBO context) {
        DashboardCommandContextBO commandContext = Objects.nonNull(context)
                ? context : new DashboardCommandContextBO();
        LocalDateTime generatedAt = Objects.nonNull(commandContext.getCurrentTime())
                ? commandContext.getCurrentTime() : LocalDateTime.now();

        // 1. 统一目标交易日和严格数据门禁，避免把上一交易日数据误标为当日实时
        LocalDate currentDate = generatedAt.toLocalDate();
        boolean tradingDay = TradingCalendar.isTradingDay(currentDate);
        LocalDate tradeDate = tradingDay ? currentDate : TradingCalendar.nextTradingDay(currentDate);
        LocalDate expectedMarketDate = TradingCalendar.prevTradingDay(tradeDate);
        DashboardCommandPhaseEnum phase = resolvePhase(generatedAt, tradingDay);
        DashboardCommandStatusEnum status = resolveStatus(commandContext, tradeDate,
                expectedMarketDate, phase, generatedAt);
        MarketBriefingResp marketBriefing = commandContext.getMarketBriefing();
        LocalDate marketDataAsOf = Objects.nonNull(marketBriefing) ? marketBriefing.getAsOf() : null;
        DecisionTodayResp decision = commandContext.getDecision();
        LocalDate decisionDataAsOf = Objects.nonNull(decision) ? decision.getDataAsOf() : null;
        LocalDateTime marketDataUpdatedAt = Objects.nonNull(marketBriefing)
                ? marketBriefing.getMarketDataUpdatedAt() : null;

        // 2. 按数据与决策状态生成结论，再按风险、新仓、失效条件生成用户动作
        PreMarketSummaryResp preMarketSummary = buildPreMarketSummary(commandContext, status,
                tradeDate, expectedMarketDate, phase, generatedAt);
        TodayOperationGuideResp operationGuide = buildOperationGuide(commandContext, tradeDate,
                expectedMarketDate, phase, status);

        // 3. 同步返回目标日、各数据截止时间和可信状态，供前端明确展示
        return DashboardCommandResp.builder()
                .tradeDate(tradeDate)
                .marketDataAsOf(marketDataAsOf)
                .marketDataUpdatedAt(marketDataUpdatedAt)
                .decisionDataAsOf(decisionDataAsOf)
                .generatedAt(generatedAt)
                .phase(phase.getCode())
                .status(status.getCode())
                .dataLevel(Objects.nonNull(marketBriefing) ? marketBriefing.getDataLevel() : "RED")
                .preMarketSummary(preMarketSummary)
                .operationGuide(operationGuide)
                .build();
    }

    private DashboardCommandPhaseEnum resolvePhase(LocalDateTime generatedAt, boolean tradingDay) {
        if (!tradingDay) {
            return DashboardCommandPhaseEnum.NON_TRADING_DAY;
        }
        LocalTime currentTime = generatedAt.toLocalTime();
        if (currentTime.isBefore(SESSION_START)) {
            return DashboardCommandPhaseEnum.PRE_MARKET;
        }
        if (!currentTime.isAfter(SESSION_END)) {
            return DashboardCommandPhaseEnum.IN_SESSION;
        }
        return DashboardCommandPhaseEnum.AFTER_CLOSE;
    }

    private DashboardCommandStatusEnum resolveStatus(DashboardCommandContextBO context,
                                                     LocalDate tradeDate,
                                                     LocalDate expectedMarketDate,
                                                     DashboardCommandPhaseEnum phase,
                                                     LocalDateTime generatedAt) {
        MarketBriefingResp marketBriefing = context.getMarketBriefing();
        if (Objects.isNull(marketBriefing)
                || Objects.isNull(marketBriefing.getAsOf())
                || "RED".equalsIgnoreCase(marketBriefing.getDataLevel())) {
            return DashboardCommandStatusEnum.BLOCKED;
        }
        if (marketBriefing.getAsOf().isBefore(expectedMarketDate)) {
            return DashboardCommandStatusEnum.STALE;
        }
        MorningBriefingResp morningBriefing = context.getMorningBriefing();
        if (Objects.nonNull(morningBriefing)
                && Objects.nonNull(morningBriefing.getTradeDate())
                && !tradeDate.equals(morningBriefing.getTradeDate())) {
            return DashboardCommandStatusEnum.STALE;
        }
        if (Boolean.TRUE.equals(context.getDecisionRunning())) {
            return DashboardCommandStatusEnum.GENERATING;
        }

        DecisionTodayResp decision = context.getDecision();
        boolean partial = Objects.isNull(morningBriefing)
                || Objects.isNull(morningBriefing.getTradeDate())
                || Objects.isNull(decision)
                || "YELLOW".equalsIgnoreCase(marketBriefing.getDataLevel())
                || (Objects.nonNull(morningBriefing)
                && "YELLOW".equalsIgnoreCase(morningBriefing.getDataLevel()));
        if (Objects.nonNull(decision)
                && (Objects.isNull(decision.getActionDate())
                || !tradeDate.equals(decision.getActionDate())
                || !isDecisionFresh(decision, tradeDate, expectedMarketDate))) {
            partial = true;
        }
        if (DashboardCommandPhaseEnum.IN_SESSION.equals(phase)
                && !hasFreshIntradayMarketData(marketBriefing, tradeDate, generatedAt)) {
            partial = true;
        }
        return partial ? DashboardCommandStatusEnum.PARTIAL : DashboardCommandStatusEnum.READY;
    }

    private PreMarketSummaryResp buildPreMarketSummary(DashboardCommandContextBO context,
                                                       DashboardCommandStatusEnum status,
                                                       LocalDate tradeDate,
                                                       LocalDate expectedMarketDate,
                                                       DashboardCommandPhaseEnum phase,
                                                       LocalDateTime generatedAt) {
        DecisionTodayResp decision = context.getDecision();
        boolean decisionFresh = isDecisionFresh(decision, tradeDate, expectedMarketDate);
        String headline = buildHeadline(context, status, tradeDate, expectedMarketDate, decisionFresh);
        MarketForecastResp forecast = buildForecast(context, status, decisionFresh, tradeDate,
                phase, generatedAt);

        // 机会只来自当日可执行决策，不再把宽泛市场主题包装成用户机会。
        List<CommandDirectionItemResp> opportunityItems = new ArrayList<>();
        if (DashboardCommandStatusEnum.READY.equals(status)
                && decisionFresh
                && CollUtil.isNotEmpty(decision.getBuys())) {
            for (DecisionItemResp buyItem : decision.getBuys()) {
                if (Objects.isNull(buyItem) || !Boolean.TRUE.equals(buyItem.getExecutableHint())) {
                    continue;
                }
                String itemName = StringUtils.isNotBlank(buyItem.getName())
                        ? buyItem.getName().trim() : buyItem.getCode();
                if (StringUtils.isBlank(itemName)) {
                    continue;
                }
                opportunityItems.add(CommandDirectionItemResp.builder()
                        .name(itemName)
                        .reason(buildBuyAdvice(buyItem))
                        .build());
                if (opportunityItems.size() >= 2) {
                    break;
                }
            }
        }

        // 风险只展示用户持仓卖出项和新鲜观察触发，不重复市场广度、涨跌停等大盘信息。
        List<CommandDirectionItemResp> riskItems = new ArrayList<>();
        if (decisionFresh && CollUtil.isNotEmpty(decision.getSells())) {
            for (DecisionItemResp sellItem : decision.getSells()) {
                if (Objects.isNull(sellItem)) {
                    continue;
                }
                String itemName = StringUtils.isNotBlank(sellItem.getName())
                        ? sellItem.getName().trim() : sellItem.getCode();
                if (StringUtils.isBlank(itemName)) {
                    continue;
                }
                riskItems.add(CommandDirectionItemResp.builder()
                        .name(itemName)
                        .reason(buildSellAdvice(sellItem))
                        .build());
                if (riskItems.size() >= 2) {
                    break;
                }
            }
        }
        if (riskItems.size() < 2 && CollUtil.isNotEmpty(context.getObserveAlerts())) {
            for (ObservePoolResp observeAlert : context.getObserveAlerts()) {
                if (Objects.isNull(observeAlert)
                        || !"TRIGGERED".equals(observeAlert.getStatus())
                        || Objects.isNull(observeAlert.getTriggeredAt())
                        || observeAlert.getTriggeredAt().toLocalDate().isBefore(expectedMarketDate)) {
                    continue;
                }
                String itemName = StringUtils.isNotBlank(observeAlert.getName())
                        ? observeAlert.getName().trim() : observeAlert.getCode();
                if (StringUtils.isBlank(itemName)) {
                    continue;
                }
                String reason = "观察条件已触发，开盘前复核";
                if (StringUtils.isNotBlank(observeAlert.getStatusHint())) {
                    reason = observeAlert.getStatusHint().trim();
                } else if (StringUtils.isNotBlank(observeAlert.getTriggerLabel())) {
                    reason = observeAlert.getTriggerLabel().trim();
                } else if (StringUtils.isNotBlank(observeAlert.getReason())) {
                    reason = observeAlert.getReason().trim();
                }
                riskItems.add(CommandDirectionItemResp.builder()
                        .name(itemName)
                        .reason(reason)
                        .build());
                if (riskItems.size() >= 2) {
                    break;
                }
            }
        }

        List<CommandWatchConditionResp> watchConditions = new ArrayList<>();
        int executableCount = Objects.nonNull(decision)
                && Objects.nonNull(decision.getExecutableCount())
                ? Math.max(0, decision.getExecutableCount()) : 0;
        if (DashboardCommandStatusEnum.BLOCKED.equals(status)
                || DashboardCommandStatusEnum.STALE.equals(status)) {
            watchConditions.add(CommandWatchConditionResp.builder()
                    .title("恢复使用")
                    .condition("行情和晨报日期恢复正常，并重新生成 " + tradeDate + " 决策后再评估新仓")
                    .build());
        } else if (DashboardCommandStatusEnum.GENERATING.equals(status)) {
            watchConditions.add(CommandWatchConditionResp.builder()
                    .title("等待生成")
                    .condition("新一轮决策完成并发布前，不执行旧候选")
                    .build());
        } else if (DashboardCommandStatusEnum.PARTIAL.equals(status)) {
            String condition = "补齐盘前数据并重新生成 " + tradeDate + " 决策后再下单";
            if (DashboardCommandPhaseEnum.IN_SESSION.equals(phase)
                    && !hasFreshIntradayMarketData(context.getMarketBriefing(), tradeDate, generatedAt)) {
                condition = "刷新盘中行情并重新生成 " + tradeDate + " 决策后再下单";
            }
            watchConditions.add(CommandWatchConditionResp.builder()
                    .title("恢复执行")
                    .condition(condition)
                    .build());
        } else if (!decisionFresh) {
            watchConditions.add(CommandWatchConditionResp.builder()
                    .title("恢复新仓")
                    .condition("生成 " + tradeDate + " 决策，且数据至少覆盖 "
                            + expectedMarketDate + " 行情后，再处理可执行候选")
                    .build());
        } else if (executableCount > 0) {
            String condition = "候选失去可执行标记或开仓门禁失效";
            if (CollUtil.isNotEmpty(decision.getBuys())) {
                for (DecisionItemResp buyItem : decision.getBuys()) {
                    if (Objects.nonNull(buyItem)
                            && Boolean.TRUE.equals(buyItem.getExecutableHint())
                            && Objects.nonNull(buyItem.getStopLossPrice())) {
                        String itemName = StringUtils.isNotBlank(buyItem.getName())
                                ? buyItem.getName().trim() : buyItem.getCode();
                        condition = itemName + "跌破止损价"
                                + formatNumber(buyItem.getStopLossPrice()) + "，或开仓门禁失效";
                        break;
                    }
                }
            }
            watchConditions.add(CommandWatchConditionResp.builder()
                    .title("取消买入")
                    .condition(condition)
                    .build());
        }

        return PreMarketSummaryResp.builder()
                .headline(headline)
                .forecast(forecast)
                .opportunityItems(opportunityItems)
                .riskItems(riskItems)
                .evidenceItems(List.of())
                .watchConditions(watchConditions)
                .build();
    }

    private MarketForecastResp buildForecast(DashboardCommandContextBO context,
                                             DashboardCommandStatusEnum status,
                                             boolean decisionFresh,
                                             LocalDate tradeDate,
                                             DashboardCommandPhaseEnum phase,
                                             LocalDateTime generatedAt) {
        if (DashboardCommandStatusEnum.BLOCKED.equals(status)
                || DashboardCommandStatusEnum.STALE.equals(status)) {
            return MarketForecastResp.builder()
                    .marketOutlook("行情数据不完整，暂不生成涨跌判断。")
                    .focusItems(List.of())
                    .riskItems(List.of())
                    .watchConditions(List.of(CommandWatchConditionResp.builder()
                            .title("补齐数据")
                            .condition("更新海外、亚太和上一交易日 A 股行情，重新生成今日决策")
                            .build()))
                    .build();
        }

        MarketBriefingResp marketBriefing = context.getMarketBriefing();
        boolean freshIntradayMarketData = hasFreshIntradayMarketData(marketBriefing, tradeDate, generatedAt);
        boolean useFreshIntradayMarketData = DashboardCommandPhaseEnum.IN_SESSION.equals(phase)
                && freshIntradayMarketData;
        if (DashboardCommandPhaseEnum.IN_SESSION.equals(phase) && !freshIntradayMarketData) {
            return MarketForecastResp.builder()
                    .marketOutlook("盘中行情超过 " + INTRADAY_MARKET_DATA_MAX_AGE_MINUTES
                            + " 分钟未更新，暂时无法判断当前走势。")
                    .focusItems(List.of())
                    .riskItems(List.of())
                    .watchConditions(List.of(CommandWatchConditionResp.builder()
                            .title("刷新行情")
                            .condition("更新盘中行情后，重新查看板块和上涨、下跌家数")
                            .build()))
                    .build();
        }
        MorningBriefingResp morningBriefing = context.getMorningBriefing();
        List<OvernightMarketQuote> overnightIndexes = Objects.nonNull(morningBriefing)
                && CollUtil.isNotEmpty(morningBriefing.getIndexQuotes())
                ? morningBriefing.getIndexQuotes() : List.of();
        List<OvernightMarketQuote> rawAsiaIndexes = Objects.nonNull(morningBriefing)
                && CollUtil.isNotEmpty(morningBriefing.getAsiaQuotes())
                ? morningBriefing.getAsiaQuotes() : List.of();
        List<OvernightMarketQuote> asiaIndexes = useFreshIntradayMarketData
                ? rawAsiaIndexes : filterQuotesAfterAshareClose(rawAsiaIndexes, marketBriefing.getAsOf());
        OvernightMarketQuote ftseA50Future = Objects.nonNull(morningBriefing)
                && Objects.nonNull(morningBriefing.getFtseA50Future())
                && Objects.nonNull(morningBriefing.getFtseA50Future().getPctChg())
                ? morningBriefing.getFtseA50Future() : null;
        BigDecimal overnightAverage = averageQuotePctChg(overnightIndexes);
        BigDecimal asiaAverage = averageQuotePctChg(asiaIndexes);
        boolean asiaWeak = Objects.nonNull(asiaAverage) && asiaAverage.compareTo(ASIA_WEAK_THRESHOLD) <= 0;
        boolean overnightWeak = Objects.nonNull(overnightAverage)
                && overnightAverage.compareTo(OVERNIGHT_WEAK_THRESHOLD) <= 0;
        boolean overnightStrong = Objects.nonNull(overnightAverage)
                && overnightAverage.compareTo(OVERNIGHT_STRONG_THRESHOLD) >= 0;
        boolean themeDataReady = hasUsableThemeData(marketBriefing, useFreshIntradayMarketData, generatedAt);
        // 单日外部波动只作为背景，只有同口径 A 股科技题材的 3/5 日趋势同时走弱才形成回避方向。
        boolean technologyPressure = themeDataReady && hasSustainedTechnologyWeakness(marketBriefing,
                useFreshIntradayMarketData, generatedAt);
        List<MarketForecastDirectionResp> focusItems = buildForecastFocusItems(marketBriefing,
                context.getDecision(), decisionFresh, technologyPressure, useFreshIntradayMarketData, generatedAt);
        List<MarketForecastDirectionResp> riskItems = buildForecastRiskItems(asiaWeak, asiaAverage,
                technologyPressure);
        List<CommandWatchConditionResp> watchConditions = buildForecastWatchConditions(marketBriefing,
                useFreshIntradayMarketData);

        StringBuilder marketOutlook = new StringBuilder();
        if (useFreshIntradayMarketData) {
            marketOutlook.append("盘中截至 ").append(formatMarketDataTime(marketBriefing.getMarketDataUpdatedAt()))
                    .append("，当前市场").append(plainMarketState(marketBriefing.getStance()));
            if (Objects.nonNull(marketBriefing.getBreadthUp()) && Objects.nonNull(marketBriefing.getBreadthDown())) {
                marketOutlook.append("；上涨 ").append(marketBriefing.getBreadthUp()).append(" 家、下跌 ")
                        .append(marketBriefing.getBreadthDown()).append(" 家。");
            } else {
                marketOutlook.append("，涨跌家数暂无数据。");
            }
            if (!themeDataReady) {
                marketOutlook.append(" 板块行情不是最近 ")
                        .append(INTRADAY_THEME_DATA_MAX_AGE_MINUTES).append(" 分钟内的，暂不判断板块方向。");
            }
            if (CollUtil.isEmpty(asiaIndexes)) {
                marketOutlook.append(" 亚太行情还没更新，当前判断只参考 A 股盘中行情。");
            }
        } else {
            marketOutlook.append(resolveOpeningJudgement(ftseA50Future, asiaWeak, overnightWeak, overnightStrong));
            String externalChanges = joinExternalChanges(ftseA50Future, overnightIndexes, asiaIndexes);
            marketOutlook.append(StringUtils.isNotBlank(externalChanges) ? "：" + externalChanges + "。" : "。");
            String previousSession = buildPreviousSessionFacts(marketBriefing);
            if (StringUtils.isNotBlank(previousSession)) {
                marketOutlook.append(previousSession);
            }
            marketOutlook.append(buildDirectionAdvice(focusItems, riskItems, marketBriefing, themeDataReady));
            if (CollUtil.isEmpty(rawAsiaIndexes)) {
                marketOutlook.append("亚太行情未更新。");
            } else if (CollUtil.isEmpty(asiaIndexes)) {
                marketOutlook.append("亚太还没开盘，未计入。");
            }
        }

        return MarketForecastResp.builder()
                .marketOutlook(marketOutlook.toString())
                .focusItems(focusItems)
                .riskItems(riskItems)
                .watchConditions(watchConditions)
                .build();
    }

    /**
     * 富时 A50 期货最直接反映 A 股开盘方向，优先使用；缺失时再看亚太和隔夜美股。
     */
    private String resolveOpeningJudgement(OvernightMarketQuote ftseA50Future,
                                           boolean asiaWeak,
                                           boolean overnightWeak,
                                           boolean overnightStrong) {
        if (Objects.nonNull(ftseA50Future)) {
            BigDecimal a50PctChg = ftseA50Future.getPctChg();
            if (a50PctChg.compareTo(OVERNIGHT_WEAK_THRESHOLD) <= 0) {
                return "预计低开";
            }
            if (a50PctChg.compareTo(OVERNIGHT_STRONG_THRESHOLD) >= 0) {
                return "预计高开";
            }
        }
        if (asiaWeak) {
            return "预计开盘偏弱";
        }
        if (overnightWeak) {
            return "预计低开";
        }
        if (overnightStrong) {
            return "预计开盘偏强";
        }
        return "预计开盘变化不大";
    }

    /**
     * 早于 A 股上一交易日收盘日期的亚太报价已反映在 A 股收盘里，不再作为盘前新信息。
     */
    private List<OvernightMarketQuote> filterQuotesAfterAshareClose(List<OvernightMarketQuote> quotes,
                                                                    LocalDate ashareAsOf) {
        if (CollUtil.isEmpty(quotes) || Objects.isNull(ashareAsOf)) {
            return quotes;
        }
        List<OvernightMarketQuote> freshQuotes = new ArrayList<>();
        for (OvernightMarketQuote quote : quotes) {
            if (Objects.isNull(quote)) {
                continue;
            }
            if (Objects.nonNull(quote.getQuoteTime()) && !quote.getQuoteTime().toLocalDate().isAfter(ashareAsOf)) {
                continue;
            }
            freshQuotes.add(quote);
        }
        return freshQuotes;
    }

    private String joinExternalChanges(OvernightMarketQuote ftseA50Future,
                                       List<OvernightMarketQuote> overnightIndexes,
                                       List<OvernightMarketQuote> asiaIndexes) {
        List<String> changes = new ArrayList<>();
        if (Objects.nonNull(ftseA50Future)) {
            changes.add("A50期货" + formatSignedPct(ftseA50Future.getPctChg()));
        }
        appendQuoteChanges(changes, overnightIndexes, 3);
        appendQuoteChanges(changes, asiaIndexes, 3);
        return String.join("，", changes);
    }

    private void appendQuoteChanges(List<String> changes, List<OvernightMarketQuote> quotes, int limit) {
        if (CollUtil.isEmpty(quotes)) {
            return;
        }
        int appended = 0;
        for (OvernightMarketQuote quote : quotes) {
            if (Objects.isNull(quote) || Objects.isNull(quote.getPctChg())) {
                continue;
            }
            String name = StringUtils.isNotBlank(quote.getName()) ? quote.getName().trim() : quote.getSymbol();
            if (StringUtils.isBlank(name)) {
                continue;
            }
            changes.add(name + formatSignedPct(quote.getPctChg()));
            appended++;
            if (appended >= limit) {
                return;
            }
        }
    }

    /**
     * 上一交易日 A 股的指数、涨跌家数、涨跌停和量能，缺哪项就不写哪项。
     */
    private String buildPreviousSessionFacts(MarketBriefingResp marketBriefing) {
        List<String> facts = new ArrayList<>();
        if (CollUtil.isNotEmpty(marketBriefing.getIndexes())) {
            for (MarketIndexItem indexItem : marketBriefing.getIndexes()) {
                if (Objects.nonNull(indexItem) && "上证指数".equals(indexItem.getName())
                        && Objects.nonNull(indexItem.getClose()) && Objects.nonNull(indexItem.getPctChg())) {
                    facts.add("上证收" + formatNumber(indexItem.getClose())
                            + "（" + formatSignedPct(indexItem.getPctChg()) + "）");
                    break;
                }
            }
        }
        if (Objects.nonNull(marketBriefing.getBreadthUp()) && Objects.nonNull(marketBriefing.getBreadthDown())) {
            facts.add("涨" + marketBriefing.getBreadthUp() + "家、跌" + marketBriefing.getBreadthDown() + "家");
        }
        if (Objects.nonNull(marketBriefing.getLimitUpCount()) && Objects.nonNull(marketBriefing.getLimitDownCount())) {
            facts.add("涨停" + marketBriefing.getLimitUpCount() + "家、跌停" + marketBriefing.getLimitDownCount() + "家");
        }
        // volumeVsMa5Pct 字段名沿用旧称，实际是较前一交易日的成交额变化
        BigDecimal volumeChangePct = marketBriefing.getVolumeVsMa5Pct();
        if (Objects.nonNull(volumeChangePct) && volumeChangePct.signum() != 0) {
            facts.add("成交额比前一天" + (volumeChangePct.signum() > 0 ? "多" : "少")
                    + volumeChangePct.abs().setScale(1, java.math.RoundingMode.HALF_UP) + "%");
        }
        if (facts.isEmpty()) {
            return null;
        }
        String dateLabel = Objects.nonNull(marketBriefing.getAsOf()) ? marketBriefing.getAsOf().toString() : "上一交易日";
        return dateLabel + " " + String.join("，", facts) + "。";
    }

    private String buildDirectionAdvice(List<MarketForecastDirectionResp> focusItems,
                                        List<MarketForecastDirectionResp> riskItems,
                                        MarketBriefingResp marketBriefing,
                                        boolean themeDataReady) {
        List<String> focusNames = new ArrayList<>();
        for (MarketForecastDirectionResp focusItem : focusItems) {
            if (Objects.nonNull(focusItem) && StringUtils.isNotBlank(focusItem.getName())) {
                focusNames.add(focusItem.getName());
            }
            if (focusNames.size() >= 2) {
                break;
            }
        }
        String advice;
        if (!focusNames.isEmpty()) {
            advice = "先看" + String.join("和", focusNames) + "，高开不追";
        } else if (themeDataReady) {
            advice = "没有连续走强的板块，不追题材";
        } else {
            LocalDate latestThemeDate = resolveLatestThemeTradeDate(marketBriefing);
            advice = Objects.nonNull(latestThemeDate)
                    ? "板块行情只更新到" + latestThemeDate + "，板块方向缺数据"
                    : "没有板块行情数据，板块方向缺数据";
        }
        for (MarketForecastDirectionResp riskItem : riskItems) {
            if (Objects.nonNull(riskItem) && StringUtils.isNotBlank(riskItem.getName())) {
                return advice + "；暂时回避" + riskItem.getName() + "。";
            }
        }
        return advice + "。";
    }

    private LocalDate resolveLatestThemeTradeDate(MarketBriefingResp marketBriefing) {
        LocalDate latestTradeDate = null;
        for (MarketHotThemeItem hotThemeItem : resolveDirectionThemeItems(marketBriefing)) {
            if (Objects.isNull(hotThemeItem) || Objects.isNull(hotThemeItem.getTradeDate())) {
                continue;
            }
            if (Objects.isNull(latestTradeDate) || hotThemeItem.getTradeDate().isAfter(latestTradeDate)) {
                latestTradeDate = hotThemeItem.getTradeDate();
            }
        }
        return latestTradeDate;
    }

    private String formatSignedPct(BigDecimal pctChg) {
        BigDecimal scaled = pctChg.setScale(2, java.math.RoundingMode.HALF_UP);
        return (scaled.signum() > 0 ? "+" : "") + scaled.toPlainString() + "%";
    }

    private List<MarketForecastDirectionResp> buildForecastFocusItems(MarketBriefingResp marketBriefing,
                                                                        DecisionTodayResp decision,
                                                                        boolean decisionFresh,
                                                                        boolean technologyPressure,
                                                                        boolean freshIntradayMarketData,
                                                                        LocalDateTime generatedAt) {
        List<MarketForecastDirectionResp> newStrengtheningItems = new ArrayList<>();
        List<MarketForecastDirectionResp> continuationItems = new ArrayList<>();
        List<MarketHotThemeItem> hotThemeItems = resolveDirectionThemeItems(marketBriefing);
        if (CollUtil.isEmpty(hotThemeItems)) {
            return continuationItems;
        }
        for (MarketHotThemeItem hotThemeItem : hotThemeItems) {
            if (Objects.isNull(hotThemeItem) || StringUtils.isBlank(hotThemeItem.getName())
                    || !isThemeDataUsable(hotThemeItem, marketBriefing, freshIntradayMarketData, generatedAt)
                    || technologyPressure && isTechnologyTheme(hotThemeItem.getName())) {
                continue;
            }
            boolean trendContinuation = isPositive(hotThemeItem.getPctChg3d())
                    && isPositive(hotThemeItem.getPctChg5d());
            boolean newStrengthening = isPositive(hotThemeItem.getPctChg3d())
                    && Objects.nonNull(hotThemeItem.getPctChg5d())
                    && hotThemeItem.getPctChg5d().signum() <= 0;
            if (!trendContinuation && !newStrengthening) {
                continue;
            }
            String themeName = hotThemeItem.getName().trim();
            List<String> watchStocks = findMatchingStocks(decision, decisionFresh, themeName);
            String latestPeriod = freshIntradayMarketData
                    ? "今天截至" + formatMarketDataTime(hotThemeItem.getSyncedAt())
                    : "最近一个交易日";
            String reason = "近3日" + formatSignedPct(hotThemeItem.getPctChg3d())
                    + "，近5日" + formatSignedPct(hotThemeItem.getPctChg5d())
                    + "，" + latestPeriod + formatPlainChange(hotThemeItem.getPctChg()) + "；"
                    + (newStrengthening ? "最近几天刚有起色" : "最近几天保持上涨") + "。";
            MarketForecastDirectionResp focusItem = MarketForecastDirectionResp.builder()
                    .name(themeName)
                    .reason(reason)
                    .watchStocks(watchStocks)
                    .action("高开不追，开盘后不跌破昨收再关注")
                    .build();
            if (newStrengthening) {
                newStrengtheningItems.add(focusItem);
            } else {
                continuationItems.add(focusItem);
            }
        }
        List<MarketForecastDirectionResp> focusItems = new ArrayList<>();
        if (CollUtil.isNotEmpty(newStrengtheningItems)) {
            focusItems.add(newStrengtheningItems.get(0));
        }
        if (CollUtil.isNotEmpty(continuationItems)) {
            focusItems.add(continuationItems.get(0));
        }
        if (focusItems.size() < 2 && newStrengtheningItems.size() > 1) {
            focusItems.add(newStrengtheningItems.get(1));
        }
        if (focusItems.size() < 2 && continuationItems.size() > 1) {
            focusItems.add(continuationItems.get(1));
        }
        return focusItems;
    }

    /**
     * 回避方向只列真实板块；涨跌家数属于市场整体状态，放在预测正文里。
     */
    private List<MarketForecastDirectionResp> buildForecastRiskItems(boolean asiaWeak,
                                                                       BigDecimal asiaAverage,
                                                                       boolean technologyPressure) {
        List<MarketForecastDirectionResp> riskItems = new ArrayList<>();
        if (technologyPressure) {
            String reason = "部分科技类板块最近3个和5个交易日都在下跌";
            if (asiaWeak) {
                reason += "，亚太市场平均" + formatPlainChange(asiaAverage);
            }
            reason += "。";
            riskItems.add(MarketForecastDirectionResp.builder()
                    .name("科技成长")
                    .reason(reason)
                    .watchStocks(List.of())
                    .action("等到不再下跌且重新上涨后再看，高开时不要追")
                    .build());
        }
        return riskItems;
    }

    /**
     * 观察条件只用能直接对照的数字：上一交易日的上涨家数、全市场一半家数和上证前高压力位。
     */
    private List<CommandWatchConditionResp> buildForecastWatchConditions(MarketBriefingResp marketBriefing,
                                                                            boolean freshIntradayMarketData) {
        List<CommandWatchConditionResp> watchConditions = new ArrayList<>();
        Integer breadthUp = marketBriefing.getBreadthUp();
        Integer breadthDown = marketBriefing.getBreadthDown();
        if (Objects.nonNull(breadthUp) && Objects.nonNull(breadthDown)) {
            int totalCount = breadthUp + breadthDown
                    + (Objects.nonNull(marketBriefing.getBreadthFlat()) ? marketBriefing.getBreadthFlat() : 0);
            int halfCount = (totalCount + 1) / 2;
            String condition;
            if (freshIntradayMarketData) {
                condition = breadthDown > breadthUp
                        ? "上涨家数回到 " + halfCount + " 家以上才算转强"
                        : "上涨家数跌破 " + halfCount + " 家说明转弱";
            } else if (breadthDown > breadthUp) {
                condition = "超过上一交易日的 " + breadthUp + " 家才算好转，超过 " + halfCount + " 家才算转强";
            } else {
                condition = "保持在 " + halfCount + " 家以上说明强势还在，跌破就转弱";
            }
            watchConditions.add(CommandWatchConditionResp.builder()
                    .title("上涨家数")
                    .condition(condition)
                    .build());
        }
        BigDecimal resistance = marketBriefing.getShanghaiKeyResistance();
        if (Objects.nonNull(resistance)) {
            watchConditions.add(CommandWatchConditionResp.builder()
                    .title("上证压力位")
                    .condition("前高 " + formatNumber(resistance) + "，站上之前不加仓")
                    .build());
        }
        return watchConditions;
    }

    private List<String> findMatchingStocks(DecisionTodayResp decision, boolean decisionFresh, String themeName) {
        List<String> watchStocks = new ArrayList<>();
        if (!decisionFresh || Objects.isNull(decision) || CollUtil.isEmpty(decision.getBuys())) {
            return watchStocks;
        }
        for (DecisionItemResp buyItem : decision.getBuys()) {
            if (Objects.isNull(buyItem) || !Boolean.TRUE.equals(buyItem.getExecutableHint())
                    || StringUtils.isBlank(buyItem.getName())
                    || StringUtils.isBlank(buyItem.getMainlineName())
                    || !themeName.equals(buyItem.getMainlineName().trim())) {
                continue;
            }
            watchStocks.add(buyItem.getName().trim());
            if (watchStocks.size() >= 2) {
                break;
            }
        }
        return watchStocks;
    }

    private boolean hasSustainedTechnologyWeakness(MarketBriefingResp marketBriefing,
                                                   boolean freshIntradayMarketData,
                                                   LocalDateTime generatedAt) {
        if (Objects.isNull(marketBriefing)) {
            return false;
        }
        List<MarketHotThemeItem> directionThemeItems = resolveDirectionThemeItems(marketBriefing);
        for (MarketHotThemeItem hotThemeItem : directionThemeItems) {
            if (Objects.nonNull(hotThemeItem) && StringUtils.isNotBlank(hotThemeItem.getName())
                    && isThemeDataUsable(hotThemeItem, marketBriefing, freshIntradayMarketData, generatedAt)
                    && isTechnologyTheme(hotThemeItem.getName())
                    && isNegative(hotThemeItem.getPctChg3d())
                    && isNegative(hotThemeItem.getPctChg5d())) {
                return true;
            }
        }
        return false;
    }

    private boolean hasUsableThemeData(MarketBriefingResp marketBriefing,
                                       boolean freshIntradayMarketData,
                                       LocalDateTime generatedAt) {
        if (Objects.isNull(marketBriefing)) {
            return false;
        }
        List<MarketHotThemeItem> directionThemeItems = resolveDirectionThemeItems(marketBriefing);
        for (MarketHotThemeItem hotThemeItem : directionThemeItems) {
            if (isThemeDataUsable(hotThemeItem, marketBriefing, freshIntradayMarketData, generatedAt)) {
                return true;
            }
        }
        return false;
    }

    private List<MarketHotThemeItem> resolveDirectionThemeItems(MarketBriefingResp marketBriefing) {
        if (Objects.isNull(marketBriefing)) {
            return List.of();
        }
        if (CollUtil.isNotEmpty(marketBriefing.getDirectionThemeItems())) {
            return marketBriefing.getDirectionThemeItems();
        }
        return CollUtil.isNotEmpty(marketBriefing.getHotThemeItems())
                ? marketBriefing.getHotThemeItems() : List.of();
    }

    private boolean isThemeDataUsable(MarketHotThemeItem hotThemeItem,
                                      MarketBriefingResp marketBriefing,
                                      boolean freshIntradayMarketData,
                                      LocalDateTime generatedAt) {
        if (Objects.isNull(hotThemeItem) || Objects.isNull(hotThemeItem.getTradeDate())
                || !hotThemeItem.getTradeDate().equals(marketBriefing.getAsOf())) {
            return false;
        }
        if (!freshIntradayMarketData) {
            return true;
        }
        LocalDateTime syncedAt = hotThemeItem.getSyncedAt();
        return Objects.nonNull(syncedAt) && !syncedAt.isAfter(generatedAt)
                && !syncedAt.isBefore(generatedAt.minusMinutes(INTRADAY_THEME_DATA_MAX_AGE_MINUTES));
    }

    private boolean isPositive(BigDecimal value) {
        return Objects.nonNull(value) && value.signum() > 0;
    }

    private boolean isNegative(BigDecimal value) {
        return Objects.nonNull(value) && value.signum() < 0;
    }

    private boolean isTechnologyTheme(String themeName) {
        return StringUtils.isNotBlank(themeName)
                && (themeName.contains("科技") || themeName.contains("半导体") || themeName.contains("芯片")
                || themeName.contains("人工智能") || themeName.contains("AI") || themeName.contains("通信"));
    }

    private BigDecimal averageQuotePctChg(List<OvernightMarketQuote> marketQuotes) {
        if (CollUtil.isEmpty(marketQuotes)) {
            return null;
        }
        BigDecimal totalPctChg = BigDecimal.ZERO;
        int validQuoteCount = 0;
        for (OvernightMarketQuote marketQuote : marketQuotes) {
            if (Objects.isNull(marketQuote) || Objects.isNull(marketQuote.getPctChg())) {
                continue;
            }
            totalPctChg = totalPctChg.add(marketQuote.getPctChg());
            validQuoteCount++;
        }
        if (validQuoteCount == 0) {
            return null;
        }
        return totalPctChg.divide(BigDecimal.valueOf(validQuoteCount), 2, java.math.RoundingMode.HALF_UP);
    }

    private String formatPlainChange(BigDecimal value) {
        if (Objects.isNull(value)) {
            return "暂无数据";
        }
        if (value.signum() > 0) {
            return "上涨" + value.abs().setScale(2, java.math.RoundingMode.HALF_UP) + "%";
        }
        if (value.signum() < 0) {
            return "下跌" + value.abs().setScale(2, java.math.RoundingMode.HALF_UP) + "%";
        }
        return "没有变化";
    }

    private String plainMarketState(String stance) {
        if ("进攻".equals(stance)) {
            return "偏强";
        }
        if ("防守".equals(stance)) {
            return "偏弱";
        }
        if ("均衡".equals(stance)) {
            return "涨跌不一";
        }
        return StringUtils.isNotBlank(stance) ? stance : "方向不明";
    }

    private boolean hasFreshIntradayMarketData(MarketBriefingResp marketBriefing,
                                                LocalDate tradeDate,
                                                LocalDateTime generatedAt) {
        if (Objects.isNull(marketBriefing)
                || !tradeDate.equals(marketBriefing.getAsOf())
                || Objects.isNull(marketBriefing.getMarketDataUpdatedAt())) {
            return false;
        }
        LocalDateTime marketDataUpdatedAt = marketBriefing.getMarketDataUpdatedAt();
        return !marketDataUpdatedAt.isAfter(generatedAt)
                && !marketDataUpdatedAt.isBefore(generatedAt.minusMinutes(INTRADAY_MARKET_DATA_MAX_AGE_MINUTES));
    }

    private String formatMarketDataTime(LocalDateTime marketDataUpdatedAt) {
        return Objects.nonNull(marketDataUpdatedAt) ? marketDataUpdatedAt.format(TIME_FORMATTER) : "--";
    }

    private String buildHeadline(DashboardCommandContextBO context,
                                 DashboardCommandStatusEnum status,
                                 LocalDate tradeDate,
                                 LocalDate expectedMarketDate,
                                 boolean decisionFresh) {
        if (DashboardCommandStatusEnum.BLOCKED.equals(status)) {
            MarketBriefingResp marketBriefing = context.getMarketBriefing();
            if (Objects.isNull(marketBriefing)) {
                return "市场简报缺失；当前没有可执行盘前结论，先完成收盘数据同步。";
            }
            if ("RED".equalsIgnoreCase(marketBriefing.getDataLevel())) {
                return "市场数据等级为 RED；当前清单不可执行，先修复缺失数据并重新生成决策。";
            }
            return "市场数据不完整；当前清单不可执行，补齐数据后重新生成目标交易日决策。";
        }
        if (DashboardCommandStatusEnum.STALE.equals(status)) {
            MarketBriefingResp marketBriefing = context.getMarketBriefing();
            if (Objects.nonNull(marketBriefing)
                    && Objects.nonNull(marketBriefing.getAsOf())
                    && marketBriefing.getAsOf().isBefore(expectedMarketDate)) {
                return "行情数据截至 " + marketBriefing.getAsOf() + "，未覆盖 "
                        + expectedMarketDate + "；刷新后重新生成 " + tradeDate + " 决策。";
            }
            MorningBriefingResp morningBriefing = context.getMorningBriefing();
            if (Objects.nonNull(morningBriefing) && Objects.nonNull(morningBriefing.getTradeDate())) {
                return "晨报对应 " + morningBriefing.getTradeDate() + "，与目标交易日 "
                        + tradeDate + " 不一致；刷新晨报后再生成决策。";
            }
            return "盘前数据日期不一致；当前清单不可执行，刷新后重新生成目标交易日决策。";
        }
        if (DashboardCommandStatusEnum.GENERATING.equals(status)) {
            return "新一轮决策正在生成；完成并发布前不沿用旧候选，只复核已有持仓风险。";
        }
        DecisionTodayResp decision = context.getDecision();
        if (!decisionFresh) {
            if (!isDecisionGeneratedForTradeDate(decision, tradeDate)) {
                return "目标交易日决策尚未生成；当前没有可执行买卖清单，先生成 "
                        + tradeDate + " 决策。";
            }
            if (Objects.isNull(decision.getDataAsOf())) {
                return "决策数据截止日缺失；当前清单不可执行，重新生成 " + tradeDate + " 决策。";
            }
            return "决策基于 " + decision.getDataAsOf() + " 行情，未覆盖 " + expectedMarketDate
                    + "；当前清单不可执行，重新生成 " + tradeDate + " 决策。";
        }
        MarketBriefingResp marketBriefing = context.getMarketBriefing();
        if (Objects.nonNull(marketBriefing)
                && Objects.nonNull(marketBriefing.getShanghaiKeyResistance())) {
            return "上证指数关键阻力位" + formatNumber(marketBriefing.getShanghaiKeyResistance())
                    + "点，突破并站稳后再提高仓位。";
        }
        if (Objects.nonNull(marketBriefing) && StringUtils.isNotBlank(marketBriefing.getStance())) {
            return "当前市场" + plainMarketState(marketBriefing.getStance())
                    + "，开盘后先看上证指数走势，以及上涨股票是否多于下跌股票。";
        }
        return "开盘后先看上证指数走势，以及上涨股票是否多于下跌股票。";
    }

    private TodayOperationGuideResp buildOperationGuide(DashboardCommandContextBO context,
                                                        LocalDate tradeDate,
                                                        LocalDate expectedMarketDate,
                                                        DashboardCommandPhaseEnum phase,
                                                        DashboardCommandStatusEnum status) {
        MarketBriefingResp marketBriefing = context.getMarketBriefing();
        BigDecimal targetPositionMin = new BigDecimal("0.40");
        BigDecimal targetPositionMax = new BigDecimal("0.60");
        BigDecimal newPositionFactor = BigDecimal.ONE;
        if (DashboardCommandStatusEnum.BLOCKED.equals(status)
                || DashboardCommandStatusEnum.STALE.equals(status)) {
            targetPositionMin = BigDecimal.ZERO;
            targetPositionMax = new BigDecimal("0.10");
            newPositionFactor = new BigDecimal("0.40");
        } else if (Objects.nonNull(marketBriefing)
                && "防守".equals(marketBriefing.getStance())
                && (Objects.isNull(marketBriefing.getStanceScore())
                || marketBriefing.getStanceScore() <= 40)) {
            targetPositionMin = new BigDecimal("0.20");
            targetPositionMax = new BigDecimal("0.40");
            newPositionFactor = new BigDecimal("0.55");
        } else if (Objects.nonNull(marketBriefing)
                && "进攻".equals(marketBriefing.getStance())
                && Objects.nonNull(marketBriefing.getStanceScore())
                && marketBriefing.getStanceScore() >= 65) {
            targetPositionMin = new BigDecimal("0.60");
            targetPositionMax = new BigDecimal("0.80");
            newPositionFactor = new BigDecimal("1.10");
        }

        DecisionTodayResp decision = context.getDecision();
        int freshTriggeredCount = countFreshTriggeredAlerts(context.getObserveAlerts(), expectedMarketDate);
        OperationGuideItemResp riskItem = buildRiskItem(decision, tradeDate,
                expectedMarketDate, freshTriggeredCount);
        OperationGuideItemResp buyItem = buildBuyItem(decision, tradeDate,
                expectedMarketDate, phase, status);
        List<OperationGuideItemResp> items = new ArrayList<>();
        if (DashboardCommandStatusEnum.BLOCKED.equals(status)
                || DashboardCommandStatusEnum.STALE.equals(status)) {
            items.add(buildInvalidationItem());
        } else if (DashboardCommandStatusEnum.GENERATING.equals(status)
                || DashboardCommandStatusEnum.PARTIAL.equals(status)
                || !isDecisionFresh(decision, tradeDate, expectedMarketDate)) {
            items.add(buyItem);
        } else {
            if (OperationGuideStatusEnum.REQUIRED.getCode().equals(riskItem.getStatus())) {
                items.add(riskItem);
            }
            if (OperationGuideStatusEnum.READY.getCode().equals(buyItem.getStatus())) {
                items.add(buyItem);
            }
        }
        for (int index = 0; index < items.size(); index++) {
            items.get(index).setPriority(index + 1);
        }

        String blockedReason = null;
        if (DashboardCommandStatusEnum.BLOCKED.equals(status)) {
            blockedReason = "市场数据缺失或等级为 RED，请先补齐数据";
        } else if (DashboardCommandStatusEnum.STALE.equals(status)) {
            blockedReason = "市场或晨报日期已过期，请先刷新数据";
        }
        String summary;
        if (DashboardCommandStatusEnum.BLOCKED.equals(status)) {
            summary = "市场数据不可用，新增仓保持禁用；补齐数据后重新生成目标交易日决策。";
        } else if (DashboardCommandStatusEnum.STALE.equals(status)) {
            summary = "市场或晨报日期已过期，新增仓保持禁用；刷新后重新生成目标交易日决策。";
        } else if (DashboardCommandStatusEnum.GENERATING.equals(status)) {
            summary = "新一轮决策正在生成，完成并发布前不执行旧候选。";
        } else if (DashboardCommandStatusEnum.PARTIAL.equals(status)) {
            summary = "盘前数据不完整，补齐并重算决策后再下单。";
        } else if (OperationGuideStatusEnum.REQUIRED.getCode().equals(riskItem.getStatus())
                && OperationGuideStatusEnum.READY.getCode().equals(buyItem.getStatus())) {
            summary = "先处理" + buildRiskSummary(decision, freshTriggeredCount) + "，再执行"
                    + buyItem.getTargetCount() + "个新仓。";
        } else if (OperationGuideStatusEnum.REQUIRED.getCode().equals(riskItem.getStatus())) {
            summary = "先处理" + buildRiskSummary(decision, freshTriggeredCount) + "。";
        } else if (OperationGuideStatusEnum.READY.getCode().equals(buyItem.getStatus())) {
            summary = "执行" + buyItem.getTargetCount() + "个新仓候选，按建议仓位和止损价下单。";
        } else if (!isDecisionGeneratedForTradeDate(decision, tradeDate)) {
            summary = "生成" + tradeDate + "决策后再下单。";
        } else if (!isDecisionFresh(decision, tradeDate, expectedMarketDate)) {
            summary = Objects.isNull(decision.getDataAsOf())
                    ? "决策数据截止日缺失，重新生成前不执行当前清单。"
                    : "决策基于 " + decision.getDataAsOf() + " 行情，未覆盖 "
                    + expectedMarketDate + "；重新生成前不执行当前清单。";
        } else {
            summary = "今天无买卖动作，保持现仓。";
        }
        return TodayOperationGuideResp.builder()
                .summary(summary)
                .targetPositionMin(targetPositionMin)
                .targetPositionMax(targetPositionMax)
                .newPositionFactor(newPositionFactor)
                .blockedReason(blockedReason)
                .items(items)
                .build();
    }

    private OperationGuideItemResp buildRiskItem(DecisionTodayResp decision,
                                                 LocalDate tradeDate,
                                                 LocalDate expectedMarketDate,
                                                 int freshTriggeredCount) {
        int sellCount = Objects.nonNull(decision) && Objects.nonNull(decision.getSellCount())
                ? Math.max(0, decision.getSellCount()) : 0;
        int targetCount = sellCount + freshTriggeredCount;
        boolean decisionGenerated = isDecisionGeneratedForTradeDate(decision, tradeDate);
        boolean decisionFresh = isDecisionFresh(decision, tradeDate, expectedMarketDate);
        OperationGuideStatusEnum status;
        String conditionText;
        if ((sellCount > 0 && decisionFresh) || freshTriggeredCount > 0) {
            status = OperationGuideStatusEnum.REQUIRED;
            conditionText = "当前有 " + sellCount + " 个卖出项、"
                    + freshTriggeredCount + " 个已触发观察项";
        } else if (sellCount > 0) {
            status = OperationGuideStatusEnum.WAIT;
            conditionText = "卖出信号数据已旧，执行前必须重新复核";
        } else if (!decisionGenerated) {
            status = OperationGuideStatusEnum.WAIT;
            conditionText = "目标交易日决策尚未生成，暂时无法确认持仓卖出项";
        } else if (!decisionFresh) {
            status = OperationGuideStatusEnum.WAIT;
            conditionText = "决策数据未覆盖最新行情，重新生成后确认持仓卖出项";
        } else {
            status = OperationGuideStatusEnum.DONE;
            conditionText = "当前无卖出项或新鲜触发提醒";
        }
        String actionText = "等待新决策确认持仓风险";
        if (OperationGuideStatusEnum.REQUIRED.equals(status)) {
            List<String> actions = new ArrayList<>();
            List<String> conditions = new ArrayList<>();
            if (decisionFresh && CollUtil.isNotEmpty(decision.getSells())) {
                for (DecisionItemResp sellItem : decision.getSells()) {
                    if (Objects.isNull(sellItem)) {
                        continue;
                    }
                    String itemName = decisionItemName(sellItem);
                    if (StringUtils.isBlank(itemName)) {
                        continue;
                    }
                    if (actions.size() < 2) {
                        actions.add(buildNamedSellAction(sellItem));
                    }
                    if (conditions.size() < 2 && StringUtils.isNotBlank(sellItem.getExitRule())) {
                        conditions.add(itemName + "：" + sellItem.getExitRule().trim());
                    }
                }
            }
            if (CollUtil.isNotEmpty(actions)) {
                actionText = String.join("；", actions);
                if (sellCount > actions.size()) {
                    actionText += "；共" + sellCount + "项";
                }
            } else if (sellCount > 0) {
                actionText = "执行" + sellCount + "项卖出/减仓";
            } else {
                actionText = "复核" + freshTriggeredCount + "个已触发观察项";
            }
            if (CollUtil.isNotEmpty(conditions)) {
                conditionText = String.join("；", conditions);
            }
            if (freshTriggeredCount > 0 && sellCount > 0) {
                actionText += "；复核" + freshTriggeredCount + "个已触发观察项";
            }
        } else if (OperationGuideStatusEnum.DONE.equals(status)) {
            actionText = "当前无优先风险动作";
        }
        return OperationGuideItemResp.builder()
                .priority(1)
                .code(OperationGuideCodeEnum.RISK_FIRST.getCode())
                .status(status.getCode())
                .title(sellCount > 0 ? "卖出/减仓" : "观察提醒")
                .actionText(actionText)
                .conditionText(conditionText)
                .targetCount(targetCount)
                .targetType(OperationTargetTypeEnum.POSITION.getCode())
                .build();
    }

    private String buildRiskSummary(DecisionTodayResp decision, int freshTriggeredCount) {
        int sellCount = Objects.nonNull(decision) && Objects.nonNull(decision.getSellCount())
                ? Math.max(0, decision.getSellCount()) : 0;
        if (sellCount > 0 && freshTriggeredCount > 0) {
            return sellCount + "项卖出/减仓和" + freshTriggeredCount + "个观察提醒";
        }
        if (sellCount > 0) {
            return sellCount + "项卖出/减仓";
        }
        return freshTriggeredCount + "个观察提醒";
    }

    private OperationGuideItemResp buildBuyItem(DecisionTodayResp decision,
                                                LocalDate tradeDate,
                                                LocalDate expectedMarketDate,
                                                DashboardCommandPhaseEnum phase,
                                                DashboardCommandStatusEnum commandStatus) {
        int executableCount = Objects.nonNull(decision) && Objects.nonNull(decision.getExecutableCount())
                ? Math.max(0, decision.getExecutableCount()) : 0;
        OperationGuideStatusEnum status;
        String conditionText;
        if (DashboardCommandStatusEnum.BLOCKED.equals(commandStatus)
                || DashboardCommandStatusEnum.STALE.equals(commandStatus)) {
            status = OperationGuideStatusEnum.BLOCKED;
            conditionText = "市场数据不可用或过期，禁止新增仓";
        } else if (DashboardCommandStatusEnum.GENERATING.equals(commandStatus)) {
            status = OperationGuideStatusEnum.WAIT;
            conditionText = "新一轮决策正在生成，完成前不沿用旧候选";
        } else if (DashboardCommandStatusEnum.PARTIAL.equals(commandStatus)) {
            status = OperationGuideStatusEnum.WAIT;
            conditionText = "盘前数据不完整，补齐并重新生成决策后再下单";
        } else if (DashboardCommandPhaseEnum.NON_TRADING_DAY.equals(phase)) {
            status = OperationGuideStatusEnum.WAIT;
            conditionText = "当前为非交易日，仅准备下个交易日计划";
        } else if (!isDecisionGeneratedForTradeDate(decision, tradeDate)) {
            status = OperationGuideStatusEnum.WAIT;
            conditionText = "目标交易日决策尚未生成";
        } else if (!isDecisionFresh(decision, tradeDate, expectedMarketDate)) {
            status = OperationGuideStatusEnum.WAIT;
            conditionText = Objects.isNull(decision.getDataAsOf())
                    ? "决策数据截止日缺失，等待重新生成"
                    : "决策仅覆盖 " + decision.getDataAsOf() + " 行情，等待重新生成";
        } else if (executableCount > 0) {
            status = OperationGuideStatusEnum.READY;
            conditionText = "仅处理仍标记为可执行的候选";
        } else {
            status = OperationGuideStatusEnum.WAIT;
            conditionText = "当前没有可执行候选，不将普通买入候选视为可执行";
        }
        String actionText = DashboardCommandStatusEnum.GENERATING.equals(commandStatus)
                ? "等待本轮决策发布" : "重新生成" + tradeDate + "决策";
        if (OperationGuideStatusEnum.READY.equals(status)) {
            DecisionItemResp executableBuy = null;
            if (CollUtil.isNotEmpty(decision.getBuys())) {
                for (DecisionItemResp buyItem : decision.getBuys()) {
                    if (Objects.nonNull(buyItem) && Boolean.TRUE.equals(buyItem.getExecutableHint())) {
                        executableBuy = buyItem;
                        break;
                    }
                }
            }
            if (Objects.nonNull(executableBuy)) {
                String itemName = decisionItemName(executableBuy);
                actionText = "买" + itemName;
                if (Objects.nonNull(executableBuy.getSuggestedWeight())) {
                    actionText += "至" + formatWeight(executableBuy.getSuggestedWeight()) + "仓位";
                }
                String priceAdvice = buildBuyPriceAdvice(executableBuy);
                if (StringUtils.isNotBlank(priceAdvice)) {
                    conditionText = priceAdvice;
                }
            } else {
                actionText = "执行" + executableCount + "个可买候选";
            }
        }
        return OperationGuideItemResp.builder()
                .priority(2)
                .code(OperationGuideCodeEnum.BUY_CONDITIONALLY.getCode())
                .status(status.getCode())
                .title(OperationGuideStatusEnum.READY.equals(status) ? "新仓计划" : "重算决策")
                .actionText(actionText)
                .conditionText(conditionText)
                .targetCount(executableCount)
                .targetType(OperationTargetTypeEnum.DECISION.getCode())
                .build();
    }

    private String buildBuyAdvice(DecisionItemResp buyItem) {
        List<String> adviceParts = new ArrayList<>();
        if (Objects.nonNull(buyItem.getSuggestedWeight())) {
            adviceParts.add("买至" + formatWeight(buyItem.getSuggestedWeight()) + "仓位");
        }
        String priceAdvice = buildBuyPriceAdvice(buyItem);
        if (StringUtils.isNotBlank(priceAdvice)) {
            adviceParts.add(priceAdvice);
        }
        if (CollUtil.isEmpty(adviceParts) && StringUtils.isNotBlank(buyItem.getReason())) {
            adviceParts.add(buyItem.getReason().trim());
        }
        return CollUtil.isNotEmpty(adviceParts)
                ? String.join("；", adviceParts) : "缺少仓位和价格，不下单";
    }

    private String buildBuyPriceAdvice(DecisionItemResp buyItem) {
        List<String> priceParts = new ArrayList<>();
        if (Objects.nonNull(buyItem.getReferencePrice())) {
            priceParts.add("参考" + formatNumber(buyItem.getReferencePrice()));
        }
        if (Objects.nonNull(buyItem.getStopLossPrice())) {
            priceParts.add("止损" + formatNumber(buyItem.getStopLossPrice()));
        }
        if (Objects.nonNull(buyItem.getTakeProfitPrice())) {
            priceParts.add("止盈" + formatNumber(buyItem.getTakeProfitPrice()));
        }
        return String.join("；", priceParts);
    }

    private String buildSellAdvice(DecisionItemResp sellItem) {
        List<String> adviceParts = new ArrayList<>();
        adviceParts.add(buildSellAction(sellItem));
        if (StringUtils.isNotBlank(sellItem.getExitRule())) {
            adviceParts.add(sellItem.getExitRule().trim());
        } else {
            if (Objects.nonNull(sellItem.getStopLossPrice())) {
                adviceParts.add("止损" + formatNumber(sellItem.getStopLossPrice()));
            }
            if (Objects.nonNull(sellItem.getTakeProfitPrice())) {
                adviceParts.add("止盈" + formatNumber(sellItem.getTakeProfitPrice()));
            }
        }
        return String.join("；", adviceParts);
    }

    private String buildSellAction(DecisionItemResp sellItem) {
        if ("SELL".equalsIgnoreCase(sellItem.getAction())) {
            return "清仓";
        }
        if (Objects.nonNull(sellItem.getSuggestedWeight())) {
            return "减至" + formatWeight(sellItem.getSuggestedWeight()) + "仓位";
        }
        return "减仓";
    }

    private String buildNamedSellAction(DecisionItemResp sellItem) {
        String itemName = decisionItemName(sellItem);
        if ("SELL".equalsIgnoreCase(sellItem.getAction())) {
            return "清仓" + itemName;
        }
        if (Objects.nonNull(sellItem.getSuggestedWeight())) {
            return itemName + buildSellAction(sellItem);
        }
        return "减仓" + itemName;
    }

    private DecisionItemResp firstDecisionItem(List<DecisionItemResp> items, boolean executableOnly) {
        if (CollUtil.isEmpty(items)) {
            return null;
        }
        for (DecisionItemResp item : items) {
            if (Objects.isNull(item)
                    || (executableOnly && !Boolean.TRUE.equals(item.getExecutableHint()))) {
                continue;
            }
            if (StringUtils.isNotBlank(decisionItemName(item))) {
                return item;
            }
        }
        return null;
    }

    private String joinDecisionItemNames(List<DecisionItemResp> items,
                                         boolean executableOnly,
                                         int totalCount) {
        if (CollUtil.isEmpty(items)) {
            return null;
        }
        List<String> names = new ArrayList<>();
        for (DecisionItemResp item : items) {
            if (Objects.isNull(item)
                    || (executableOnly && !Boolean.TRUE.equals(item.getExecutableHint()))) {
                continue;
            }
            String itemName = decisionItemName(item);
            if (StringUtils.isBlank(itemName)) {
                continue;
            }
            names.add(itemName);
            if (names.size() >= 2) {
                break;
            }
        }
        if (CollUtil.isEmpty(names)) {
            return null;
        }
        String nameText = String.join("、", names);
        return totalCount > names.size() ? nameText + "等" + totalCount + "项" : nameText;
    }

    private String decisionItemName(DecisionItemResp item) {
        return StringUtils.isNotBlank(item.getName()) ? item.getName().trim() : item.getCode();
    }

    private String formatWeight(BigDecimal weight) {
        return formatNumber(weight.multiply(new BigDecimal("100"))) + "%";
    }

    private String formatNumber(BigDecimal number) {
        return number.stripTrailingZeros().toPlainString();
    }

    private OperationGuideItemResp buildInvalidationItem() {
        return OperationGuideItemResp.builder()
                .priority(3)
                .code(OperationGuideCodeEnum.REFRESH_DATA.getCode())
                .status(OperationGuideStatusEnum.BLOCKED.getCode())
                .title("刷新数据")
                .actionText("暂停新增仓位，先刷新数据")
                .conditionText("行情和晨报日期恢复正常，并重新生成今日决策后再恢复新仓")
                .targetCount(0)
                .targetType(OperationTargetTypeEnum.DATA.getCode())
                .build();
    }

    private boolean isDecisionFresh(DecisionTodayResp decision,
                                    LocalDate tradeDate,
                                    LocalDate expectedMarketDate) {
        return isDecisionGeneratedForTradeDate(decision, tradeDate)
                && Objects.nonNull(decision.getDataAsOf())
                && !decision.getDataAsOf().isBefore(expectedMarketDate);
    }

    private boolean isDecisionGeneratedForTradeDate(DecisionTodayResp decision, LocalDate tradeDate) {
        return Objects.nonNull(decision)
                && Objects.nonNull(decision.getActionDate())
                && tradeDate.equals(decision.getActionDate())
                && Boolean.TRUE.equals(decision.getGenerated());
    }

    private int countFreshTriggeredAlerts(List<ObservePoolResp> observeAlerts,
                                          LocalDate expectedMarketDate) {
        if (CollUtil.isEmpty(observeAlerts)) {
            return 0;
        }
        int triggeredCount = 0;
        for (ObservePoolResp observeAlert : observeAlerts) {
            if (Objects.nonNull(observeAlert)
                    && "TRIGGERED".equals(observeAlert.getStatus())
                    && Objects.nonNull(observeAlert.getTriggeredAt())
                    && !observeAlert.getTriggeredAt().toLocalDate().isBefore(expectedMarketDate)) {
                triggeredCount++;
            }
        }
        return triggeredCount;
    }
}
