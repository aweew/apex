package com.awe.apex.quant.market;

import cn.hutool.core.collection.CollUtil;
import com.awe.apex.common.util.StringUtils;
import com.awe.apex.quant.domain.dto.MarketBriefingResp;
import com.awe.apex.quant.domain.dto.MarketEmotionResp;
import com.awe.apex.quant.domain.dto.MarketHotThemeItem;
import com.awe.apex.quant.domain.dto.MarketThemeStockItem;
import com.awe.apex.quant.domain.dto.MarketTipItem;
import com.awe.apex.quant.domain.entity.LimitUpPool;
import com.awe.apex.quant.domain.entity.SectorConstituent;
import com.awe.apex.quant.domain.entity.StockBasic;
import com.awe.apex.quant.mapper.LimitUpPoolMapper;
import com.awe.apex.quant.mapper.SectorConstituentMapper;
import com.awe.apex.quant.mapper.StockBasicMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 主线与情绪卡片：情绪阶段、题材状态与龙头、卡片提示
 */
@Slf4j
@Component
public class MainlineInsightAssembler {

    public static final String STAGE_FREEZE = "FREEZE";
    public static final String STAGE_REPAIR = "REPAIR";
    public static final String STAGE_FERMENT = "FERMENT";
    public static final String STAGE_CLIMAX = "CLIMAX";
    public static final String STAGE_EBB = "EBB";

    public static final String STATUS_STRENGTHEN = "STRENGTHEN";
    public static final String STATUS_START = "START";
    public static final String STATUS_DIVERGE = "DIVERGE";
    public static final String STATUS_RETREAT = "RETREAT";
    public static final String STATUS_FLAT = "FLAT";

    public static final String TIP_INDEX = "INDEX";
    public static final String TIP_EMOTION = "EMOTION";
    public static final String TIP_THEME = "THEME";

    private static final int LIMIT_UP_STOCK_LIMIT = 5;
    private static final int THEME_TIP_LIMIT = 3;
    private static final long CONSTITUENT_TTL_MS = 600_000L;

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    /**
     * 板块成分股缓存：板块代码 → 最新交易日成分股；成分股按需同步、变化慢，避免每次出简报都查库
     */
    private final Map<String, CachedConstituents> constituentCache = new ConcurrentHashMap<>();

    @Resource
    private LimitUpPoolMapper limitUpPoolMapper;

    @Resource
    private SectorConstituentMapper sectorConstituentMapper;

    @Resource
    private StockBasicMapper stockBasicMapper;

    /**
     * 给简报补充情绪快照、题材状态与龙头、主线卡片提示（原地修改简报）
     *
     * @param resp 已覆盖实时涨跌停和主线题材的简报
     * @param brokenCount 实时炸板家数，不可得时为空
     */
    public void apply(MarketBriefingResp resp, Integer brokenCount) {
        if (Objects.isNull(resp)) {
            return;
        }
        List<LimitUpPool> todayPool = List.of();
        List<LimitUpPool> prevPool = List.of();
        LocalDate poolDate = null;
        try {
            poolDate = latestPoolDate(null);
            if (Objects.nonNull(poolDate)) {
                todayPool = loadPool(poolDate);
                LocalDate prevDate = latestPoolDate(poolDate);
                if (Objects.nonNull(prevDate)) {
                    prevPool = loadPool(prevDate);
                }
            }
        } catch (Exception ex) {
            log.debug("主线卡片读取涨停池失败，原因={}", ex.getMessage());
        }

        MarketEmotionResp emotion = buildEmotion(resp, poolDate, todayPool, prevPool, brokenCount);
        resp.setEmotion(emotion);

        Map<String, LimitUpPool> todayPoolByCode = new HashMap<>();
        for (LimitUpPool row : todayPool) {
            String code = MarketCodeUtils.normalizeHoldingCode(row.getCode());
            if (StringUtils.isNotBlank(code)) {
                todayPoolByCode.put(code, row);
            }
        }
        List<MarketHotThemeItem> themes = Objects.nonNull(resp.getHotThemeItems())
                ? resp.getHotThemeItems() : List.of();
        for (MarketHotThemeItem theme : themes) {
            if (Objects.isNull(theme)) {
                continue;
            }
            enrichTheme(theme, todayPoolByCode);
        }
        resp.setMainlineTips(buildMainlineTips(resp.getTips(), emotion, themes));
    }

    /**
     * 根据涨跌停、炸板、连板高度和昨涨停溢价判定情绪阶段
     *
     * @param resp 简报（取实时涨跌停家数）
     * @param poolDate 涨停池交易日
     * @param todayPool 当日涨停池
     * @param prevPool 前一交易日涨停池
     * @param brokenCount 实时炸板家数
     * @return 情绪快照
     */
    MarketEmotionResp buildEmotion(MarketBriefingResp resp, LocalDate poolDate, List<LimitUpPool> todayPool,
                                   List<LimitUpPool> prevPool, Integer brokenCount) {
        Integer limitUp = Objects.nonNull(resp.getLimitUpCount()) ? resp.getLimitUpCount()
                : (CollUtil.isNotEmpty(todayPool) ? todayPool.size() : null);
        Integer limitDown = resp.getLimitDownCount();
        int maxLianban = 0;
        Map<String, LimitUpPool> todayByCode = new HashMap<>();
        for (LimitUpPool row : todayPool) {
            int lianban = Objects.nonNull(row.getLianban()) ? row.getLianban() : 1;
            maxLianban = Math.max(maxLianban, lianban);
            todayByCode.put(MarketCodeUtils.normalizeHoldingCode(row.getCode()), row);
        }

        BigDecimal brokenRate = null;
        if (Objects.nonNull(brokenCount) && Objects.nonNull(limitUp) && limitUp + brokenCount > 0) {
            brokenRate = BigDecimal.valueOf(brokenCount * 100.0 / (limitUp + brokenCount))
                    .setScale(1, RoundingMode.HALF_UP);
        }

        // 昨日涨停今日表现：今日涨跌幅取 stock_basic（随行情同步），缺失时退回今日涨停池
        BigDecimal prevAvgPct = null;
        BigDecimal promoteRate = null;
        if (CollUtil.isNotEmpty(prevPool)) {
            Map<String, BigDecimal> pctByCode = loadStockPct(prevPool);
            BigDecimal pctSum = BigDecimal.ZERO;
            int pctCount = 0;
            int promoted = 0;
            for (LimitUpPool prev : prevPool) {
                String code = MarketCodeUtils.normalizeHoldingCode(prev.getCode());
                LimitUpPool cur = todayByCode.get(code);
                int prevLianban = Objects.nonNull(prev.getLianban()) ? prev.getLianban() : 1;
                if (Objects.nonNull(cur) && Objects.nonNull(cur.getLianban()) && cur.getLianban() > prevLianban) {
                    promoted++;
                }
                BigDecimal pct = pctByCode.get(code);
                if (Objects.isNull(pct) && Objects.nonNull(cur)) {
                    pct = cur.getPctChg();
                }
                if (Objects.nonNull(pct)) {
                    pctSum = pctSum.add(pct);
                    pctCount++;
                }
            }
            if (pctCount > 0) {
                prevAvgPct = pctSum.divide(BigDecimal.valueOf(pctCount), 2, RoundingMode.HALF_UP);
            }
            promoteRate = BigDecimal.valueOf(promoted * 100.0 / prevPool.size()).setScale(1, RoundingMode.HALF_UP);
        }

        MarketEmotionResp emotion = MarketEmotionResp.builder()
                .tradeDate(poolDate)
                .limitUpCount(limitUp)
                .limitDownCount(limitDown)
                .brokenCount(brokenCount)
                .brokenRate(brokenRate)
                .maxLianban(maxLianban > 0 ? maxLianban : null)
                .prevLimitUpCount(CollUtil.isNotEmpty(prevPool) ? prevPool.size() : null)
                .prevLimitUpAvgPct(prevAvgPct)
                .promoteRate(promoteRate)
                .build();
        resolveStage(emotion);
        return emotion;
    }

    /**
     * 情绪阶段判定，按冰点 → 退潮 → 高潮 → 发酵 → 修复的顺序取第一个命中
     *
     * @param emotion 已填充指标的情绪快照，原地写入阶段
     */
    void resolveStage(MarketEmotionResp emotion) {
        Integer limitUp = emotion.getLimitUpCount();
        if (Objects.isNull(limitUp)) {
            return;
        }
        int limitDown = Objects.nonNull(emotion.getLimitDownCount()) ? emotion.getLimitDownCount() : 0;
        int maxLianban = Objects.nonNull(emotion.getMaxLianban()) ? emotion.getMaxLianban() : 0;
        BigDecimal brokenRate = emotion.getBrokenRate();
        BigDecimal prevAvg = emotion.getPrevLimitUpAvgPct();
        List<String> reasons = new ArrayList<>();
        reasons.add("涨停" + limitUp + "家");
        if (limitDown > 0) {
            reasons.add("跌停" + limitDown + "家");
        }
        if (Objects.nonNull(brokenRate)) {
            reasons.add("炸板率" + brokenRate.stripTrailingZeros().toPlainString() + "%");
        }
        if (Objects.nonNull(prevAvg)) {
            reasons.add("昨涨停今日" + signedPct(prevAvg));
        }
        if (maxLianban > 0) {
            reasons.add("最高" + maxLianban + "板");
        }

        String stage;
        if (limitUp <= 30 || (limitDown >= 20 && limitDown > limitUp)
                || (Objects.nonNull(prevAvg) && prevAvg.compareTo(new BigDecimal("-3")) <= 0)) {
            stage = STAGE_FREEZE;
        } else if ((Objects.nonNull(brokenRate) && brokenRate.compareTo(new BigDecimal("40")) >= 0)
                || (Objects.nonNull(prevAvg) && prevAvg.signum() < 0)) {
            stage = STAGE_EBB;
        } else if (limitUp >= 100 && maxLianban >= 6
                && (Objects.isNull(brokenRate) || brokenRate.compareTo(new BigDecimal("25")) < 0)) {
            stage = STAGE_CLIMAX;
        } else if (limitUp >= 60 && Objects.nonNull(prevAvg) && prevAvg.compareTo(new BigDecimal("2")) >= 0
                && (Objects.isNull(brokenRate) || brokenRate.compareTo(new BigDecimal("30")) < 0)) {
            stage = STAGE_FERMENT;
        } else {
            stage = STAGE_REPAIR;
        }
        emotion.setStage(stage);
        emotion.setStageLabel(stageLabel(stage));
        emotion.setStageReason(String.join(" · ", reasons));
    }

    /**
     * 判定题材状态：用 5 日（缺失时 3 日）累计涨幅减去今日涨幅估算此前强度，再结合今日方向
     *
     * @param pctChg 今日涨跌幅
     * @param pctChg5d 近 5 日涨跌幅（含今日）
     * @param pctChg3d 近 3 日涨跌幅（含今日）
     * @return 状态 code
     */
    static String resolveThemeStatus(BigDecimal pctChg, BigDecimal pctChg5d, BigDecimal pctChg3d) {
        if (Objects.isNull(pctChg)) {
            return null;
        }
        BigDecimal span = Objects.nonNull(pctChg5d) ? pctChg5d : pctChg3d;
        BigDecimal before = Objects.nonNull(span) ? span.subtract(pctChg) : null;
        double today = pctChg.doubleValue();
        if (today >= 2 && Objects.nonNull(before) && before.doubleValue() <= 1) {
            return STATUS_START;
        }
        if (today >= 0.5) {
            return STATUS_STRENGTHEN;
        }
        if (today <= -0.5) {
            if (Objects.nonNull(span) && span.signum() > 0) {
                return STATUS_DIVERGE;
            }
            return STATUS_RETREAT;
        }
        return STATUS_FLAT;
    }

    /**
     * 组装主线卡片提示：指数最多一条、情绪一条、题材按状态各一条
     *
     * @param briefingTips 简报原有提示（取第一条指数类风险提示）
     * @param emotion 情绪快照
     * @param themes 已补充状态的题材
     * @return 卡片提示
     */
    List<MarketTipItem> buildMainlineTips(List<MarketTipItem> briefingTips, MarketEmotionResp emotion,
                                          List<MarketHotThemeItem> themes) {
        List<MarketTipItem> tips = new ArrayList<>();
        MarketTipItem indexTip = pickIndexTip(briefingTips);
        if (Objects.nonNull(indexTip)) {
            tips.add(indexTip);
        }
        MarketTipItem emotionTip = buildEmotionTip(emotion);
        if (Objects.nonNull(emotionTip)) {
            tips.add(emotionTip);
        }

        // 每种状态只取最有代表性的一个题材，避免同类提示刷屏
        Map<String, MarketHotThemeItem> representative = new LinkedHashMap<>();
        for (String status : List.of(STATUS_STRENGTHEN, STATUS_START, STATUS_DIVERGE, STATUS_RETREAT)) {
            MarketHotThemeItem best = null;
            for (MarketHotThemeItem theme : themes) {
                if (Objects.isNull(theme) || !status.equals(theme.getStatus())) {
                    continue;
                }
                if (Objects.isNull(best) || themeStrength(theme).compareTo(themeStrength(best)) > 0) {
                    best = theme;
                }
            }
            if (Objects.nonNull(best)) {
                representative.put(status, best);
            }
        }
        int themeTipCount = 0;
        for (Map.Entry<String, MarketHotThemeItem> entry : representative.entrySet()) {
            if (themeTipCount >= THEME_TIP_LIMIT) {
                break;
            }
            MarketTipItem tip = buildThemeTip(entry.getKey(), entry.getValue());
            if (Objects.nonNull(tip)) {
                tips.add(tip);
                themeTipCount++;
            }
        }
        return tips;
    }

    /**
     * 补充题材状态、板块内涨停股和龙头
     *
     * @param theme 题材
     * @param todayPoolByCode 当日涨停池，按规范化代码索引
     */
    private void enrichTheme(MarketHotThemeItem theme, Map<String, LimitUpPool> todayPoolByCode) {
        String status = resolveThemeStatus(theme.getPctChg(), theme.getPctChg5d(), theme.getPctChg3d());
        theme.setStatus(status);
        theme.setStatusLabel(themeStatusLabel(status));
        if (StringUtils.isBlank(theme.getCode())) {
            return;
        }
        List<SectorConstituent> members = loadConstituents(theme.getCode(), theme.getBoardType());
        if (CollUtil.isEmpty(members)) {
            return;
        }
        List<MarketThemeStockItem> limitUps = new ArrayList<>();
        Map<String, String> firstSealByCode = new HashMap<>();
        SectorConstituent topGainer = null;
        for (SectorConstituent member : members) {
            String code = MarketCodeUtils.normalizeHoldingCode(member.getStockCode());
            LimitUpPool pool = todayPoolByCode.get(code);
            if (Objects.nonNull(pool)) {
                limitUps.add(MarketThemeStockItem.builder()
                        .code(code)
                        .name(StringUtils.isNotBlank(pool.getName()) ? pool.getName() : member.getStockName())
                        .pctChg(pool.getPctChg())
                        .lianban(Objects.nonNull(pool.getLianban()) ? pool.getLianban() : 1)
                        .build());
                firstSealByCode.put(code, StringUtils.isNotBlank(pool.getFirstSealTime())
                        ? pool.getFirstSealTime() : "999999");
            }
            if (Objects.nonNull(member.getPctChg())
                    && (Objects.isNull(topGainer) || member.getPctChg().compareTo(topGainer.getPctChg()) > 0)) {
                topGainer = member;
            }
        }
        // 连板高的在前，同板按首次封板时间早的在前
        limitUps.sort(Comparator.comparing(MarketThemeStockItem::getLianban, Comparator.reverseOrder())
                .thenComparing(item -> firstSealByCode.getOrDefault(item.getCode(), "999999")));
        theme.setLimitUpCount(limitUps.size());
        theme.setLimitUpStocks(limitUps.size() > LIMIT_UP_STOCK_LIMIT
                ? new ArrayList<>(limitUps.subList(0, LIMIT_UP_STOCK_LIMIT)) : limitUps);
        if (CollUtil.isNotEmpty(limitUps)) {
            theme.setLeader(limitUps.get(0));
        } else if (Objects.nonNull(topGainer)) {
            theme.setLeader(MarketThemeStockItem.builder()
                    .code(MarketCodeUtils.normalizeHoldingCode(topGainer.getStockCode()))
                    .name(topGainer.getStockName())
                    .pctChg(topGainer.getPctChg())
                    .build());
        }
    }

    /**
     * 读取板块最新交易日成分股（带 10 分钟内存缓存）
     *
     * @param sectorCode 板块代码
     * @param boardType 板块类型
     * @return 成分股，未同步时为空列表
     */
    private List<SectorConstituent> loadConstituents(String sectorCode, String boardType) {
        String type = StringUtils.isNotBlank(boardType) ? boardType : "CONCEPT";
        String cacheKey = type + ":" + sectorCode;
        long now = System.currentTimeMillis();
        CachedConstituents cached = constituentCache.get(cacheKey);
        if (Objects.nonNull(cached) && now - cached.loadedAtMs < CONSTITUENT_TTL_MS) {
            return cached.rows;
        }
        List<SectorConstituent> rows = List.of();
        try {
            SectorConstituent latest = sectorConstituentMapper.selectOne(Wrappers.<SectorConstituent>lambdaQuery()
                    .eq(SectorConstituent::getSectorCode, sectorCode)
                    .eq(SectorConstituent::getBoardType, type)
                    .orderByDesc(SectorConstituent::getTradeDate)
                    .last("LIMIT 1"), false);
            if (Objects.nonNull(latest) && Objects.nonNull(latest.getTradeDate())) {
                rows = sectorConstituentMapper.selectList(Wrappers.<SectorConstituent>lambdaQuery()
                        .eq(SectorConstituent::getSectorCode, sectorCode)
                        .eq(SectorConstituent::getBoardType, type)
                        .eq(SectorConstituent::getTradeDate, latest.getTradeDate()));
            }
        } catch (Exception ex) {
            log.debug("主线卡片读取板块成分股失败，板块={}，原因={}", sectorCode, ex.getMessage());
            return List.of();
        }
        constituentCache.put(cacheKey, new CachedConstituents(rows, now));
        return rows;
    }

    /**
     * 涨停池最近交易日
     *
     * @param before 仅取早于该日的交易日，为空取最新
     * @return 交易日，无数据为空
     */
    private LocalDate latestPoolDate(LocalDate before) {
        LimitUpPool latest = limitUpPoolMapper.selectOne(Wrappers.<LimitUpPool>lambdaQuery()
                .lt(Objects.nonNull(before), LimitUpPool::getTradeDate, before)
                .orderByDesc(LimitUpPool::getTradeDate)
                .last("LIMIT 1"), false);
        return Objects.nonNull(latest) ? latest.getTradeDate() : null;
    }

    /**
     * 读取指定交易日涨停池
     *
     * @param tradeDate 交易日
     * @return 涨停池
     */
    private List<LimitUpPool> loadPool(LocalDate tradeDate) {
        List<LimitUpPool> rows = limitUpPoolMapper.selectList(Wrappers.<LimitUpPool>lambdaQuery()
                .eq(LimitUpPool::getTradeDate, tradeDate));
        return Objects.nonNull(rows) ? rows : List.of();
    }

    /**
     * 读取昨日涨停股今日涨跌幅
     *
     * @param prevPool 前一交易日涨停池
     * @return 规范化代码 → 涨跌幅
     */
    private Map<String, BigDecimal> loadStockPct(List<LimitUpPool> prevPool) {
        Map<String, BigDecimal> result = new HashMap<>();
        List<String> codes = new ArrayList<>();
        for (LimitUpPool row : prevPool) {
            if (StringUtils.isNotBlank(row.getCode())) {
                codes.add(row.getCode());
            }
        }
        if (codes.isEmpty()) {
            return result;
        }
        try {
            List<StockBasic> basics = stockBasicMapper.selectList(Wrappers.<StockBasic>lambdaQuery()
                    .in(StockBasic::getCode, codes));
            for (StockBasic basic : basics) {
                if (Objects.nonNull(basic.getPctChg())) {
                    result.put(MarketCodeUtils.normalizeHoldingCode(basic.getCode()), basic.getPctChg());
                }
            }
        } catch (Exception ex) {
            log.debug("主线卡片读取昨涨停股涨跌幅失败，原因={}", ex.getMessage());
        }
        return result;
    }

    /**
     * 从简报提示中取第一条指数层面的风险或强势提示
     *
     * @param briefingTips 简报提示
     * @return 指数提示，没有时为空
     */
    private MarketTipItem pickIndexTip(List<MarketTipItem> briefingTips) {
        if (CollUtil.isEmpty(briefingTips)) {
            return null;
        }
        MarketTipItem fallback = null;
        for (MarketTipItem tip : briefingTips) {
            if (Objects.isNull(tip) || StringUtils.isBlank(tip.getText())) {
                continue;
            }
            String text = tip.getText();
            // 题材、涨停相关的旧提示由本卡片的情绪和题材提示替代
            if (text.contains("主线") || text.contains("涨停") || text.contains("连板")) {
                continue;
            }
            if ("danger".equals(tip.getLevel())) {
                return indexTipOf(tip);
            }
            if (Objects.isNull(fallback) && "warn".equals(tip.getLevel())) {
                fallback = tip;
            }
        }
        return Objects.nonNull(fallback) ? indexTipOf(fallback) : null;
    }

    /**
     * 复制为指数类提示，不修改简报原提示
     *
     * @param tip 原提示
     * @return 指数提示
     */
    private MarketTipItem indexTipOf(MarketTipItem tip) {
        return MarketTipItem.builder()
                .level(tip.getLevel())
                .text(tip.getText())
                .category(TIP_INDEX)
                .build();
    }

    /**
     * 情绪阶段对应的操作提示
     *
     * @param emotion 情绪快照
     * @return 提示，阶段未知时为空
     */
    private MarketTipItem buildEmotionTip(MarketEmotionResp emotion) {
        if (Objects.isNull(emotion) || StringUtils.isBlank(emotion.getStage())) {
            return null;
        }
        String level;
        String advice;
        switch (emotion.getStage()) {
            case STAGE_FREEZE -> {
                level = "danger";
                advice = "短线亏钱效应集中，新开仓等昨涨停溢价转正再说。";
            }
            case STAGE_EBB -> {
                level = "danger";
                advice = "高位股容易补跌，回避连板接力，持有的高位股逢反抽减。";
            }
            case STAGE_CLIMAX -> {
                level = "warn";
                advice = "次日容易分歧，不在加速板上追，持有的前排可分批止盈。";
            }
            case STAGE_FERMENT -> {
                level = "info";
                advice = "接力有赚钱效应，可跟主线内前排，跟风股不追。";
            }
            default -> {
                level = "info";
                advice = "只做主线前排，仓位不宜重。";
            }
        }
        return MarketTipItem.builder()
                .level(level)
                .category(TIP_EMOTION)
                .text("情绪" + emotion.getStageLabel() + "（" + emotion.getStageReason() + "）：" + advice)
                .build();
    }

    /**
     * 单个题材的操作提示，写明涨幅、涨停家数和龙头
     *
     * @param status 题材状态
     * @param theme 题材
     * @return 提示
     */
    private MarketTipItem buildThemeTip(String status, MarketHotThemeItem theme) {
        String name = theme.getName();
        String span = Objects.nonNull(theme.getPctChg5d())
                ? "5日" + signedPct(theme.getPctChg5d())
                : (Objects.nonNull(theme.getPctChg3d()) ? "3日" + signedPct(theme.getPctChg3d()) : null);
        String today = "今日" + signedPct(theme.getPctChg());
        String facts = Objects.nonNull(span) ? span + "、" + today : today;
        StringBuilder detail = new StringBuilder();
        if (Objects.nonNull(theme.getLimitUpCount()) && theme.getLimitUpCount() > 0) {
            detail.append("，板块内涨停").append(theme.getLimitUpCount()).append("家");
        }
        MarketThemeStockItem leader = theme.getLeader();
        if (Objects.nonNull(leader) && StringUtils.isNotBlank(leader.getName())) {
            detail.append("，龙头").append(leader.getName());
            if (Objects.nonNull(leader.getLianban())) {
                detail.append(leader.getLianban() > 1 ? leader.getLianban() + "连板" : "涨停");
            } else if (Objects.nonNull(leader.getPctChg())) {
                detail.append(signedPct(leader.getPctChg()));
            }
        }
        String level;
        String text;
        switch (status) {
            case STATUS_STRENGTHEN -> {
                level = "info";
                text = name + " " + facts + "，继续走强" + detail + "；回踩分时均线再考虑，不追加速。";
            }
            case STATUS_START -> {
                level = "info";
                text = name + " " + facts + "，此前偏弱，属首日启动" + detail + "；等次日承接确认再参与。";
            }
            case STATUS_DIVERGE -> {
                level = "warn";
                text = name + " " + facts + "，高位分歧" + detail + "；持有的看龙头能否回封，不新开仓。";
            }
            case STATUS_RETREAT -> {
                level = "danger";
                text = name + " " + facts + "，连续走弱" + detail + "；相关持仓优先减，不抄底。";
            }
            default -> {
                return null;
            }
        }
        return MarketTipItem.builder()
                .level(level)
                .text(text)
                .category(TIP_THEME)
                .themeName(name)
                .build();
    }

    /**
     * 题材强度，用于在同状态题材中挑代表：板块内涨停家数优先，其次 5 日涨幅
     *
     * @param theme 题材
     * @return 强度值
     */
    private BigDecimal themeStrength(MarketHotThemeItem theme) {
        BigDecimal limitUps = BigDecimal.valueOf(Objects.nonNull(theme.getLimitUpCount()) ? theme.getLimitUpCount() : 0);
        BigDecimal span = Objects.nonNull(theme.getPctChg5d()) ? theme.getPctChg5d()
                : (Objects.nonNull(theme.getPctChg3d()) ? theme.getPctChg3d() : BigDecimal.ZERO);
        return limitUps.multiply(HUNDRED).add(span.abs());
    }

    /**
     * 情绪阶段展示名
     *
     * @param stage 阶段 code
     * @return 展示名
     */
    private static String stageLabel(String stage) {
        return switch (stage) {
            case STAGE_FREEZE -> "冰点";
            case STAGE_EBB -> "退潮";
            case STAGE_CLIMAX -> "高潮";
            case STAGE_FERMENT -> "发酵";
            default -> "修复";
        };
    }

    /**
     * 题材状态展示名
     *
     * @param status 状态 code
     * @return 展示名，状态为空时为空
     */
    private static String themeStatusLabel(String status) {
        if (Objects.isNull(status)) {
            return null;
        }
        return switch (status) {
            case STATUS_STRENGTHEN -> "加强";
            case STATUS_START -> "新启动";
            case STATUS_DIVERGE -> "分歧";
            case STATUS_RETREAT -> "退潮";
            default -> "震荡";
        };
    }

    /**
     * 带符号的百分比文案
     *
     * @param pct 百分比
     * @return 如 +1.23%
     */
    private static String signedPct(BigDecimal pct) {
        if (Objects.isNull(pct)) {
            return "--";
        }
        BigDecimal scaled = pct.setScale(2, RoundingMode.HALF_UP);
        return (scaled.signum() > 0 ? "+" : "") + scaled.toPlainString() + "%";
    }

    /**
     * 成分股缓存项
     */
    private static final class CachedConstituents {
        private final List<SectorConstituent> rows;
        private final long loadedAtMs;

        /**
         * @param rows 成分股
         * @param loadedAtMs 加载时间
         */
        private CachedConstituents(List<SectorConstituent> rows, long loadedAtMs) {
            this.rows = rows;
            this.loadedAtMs = loadedAtMs;
        }
    }
}
