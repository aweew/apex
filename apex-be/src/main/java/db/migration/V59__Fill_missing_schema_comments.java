package db.migration;

import org.flywaydb.core.api.migration.BaseJavaMigration;
import org.flywaydb.core.api.migration.Context;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 为缺少数据库 COMMENT 的表和字段补齐业务注释。
 * <p>
 * 字段定义从 information_schema 实时读取并原样回写，只补充为空的注释，不覆盖已有注释。
 */
public class V59__Fill_missing_schema_comments extends BaseJavaMigration {

    /**
     * 表注释使用的字段占位符。
     */
    static final String TABLE_MARKER = "*";

    private static final Pattern IDENTIFIER = Pattern.compile("^[A-Za-z0-9_]+$");

    private static final Pattern CURRENT_TIMESTAMP = Pattern.compile("(?i)^CURRENT_TIMESTAMP(\\(\\d\\))?$");

    private static final Pattern ON_UPDATE = Pattern.compile("(?i)on update CURRENT_TIMESTAMP(\\(\\d\\))?");

    /**
     * 注释目录，每行格式为 表名|字段名|注释，字段名为 * 表示表注释。
     */
    static final String CATALOG = """
            bot_call_audit|*|Bot工具调用审计记录
            bot_call_audit|id|主键
            bot_call_audit|request_id|请求号
            bot_call_audit|operation|调用的工具名
            bot_call_audit|user_id|微信用户标识
            bot_call_audit|conversation_id|微信会话标识
            bot_call_audit|data_level|结果数据级别
            bot_call_audit|error_message|错误原因
            bot_call_audit|duration_ms|调用耗时毫秒
            bot_call_audit|create_time|创建时间
            daily_action|mainline_match|是否匹配当日主线：1是，0否
            daily_action|mainline_name|匹配的主线名称
            daily_action|score_explain|评分与仓位拆解说明
            daily_action|strategies_csv|共振策略ID列表，逗号分隔
            daily_action|valuation_level|估值档位
            daily_action|valuation_label|估值中文标签
            daily_action|valuation_score|估值综合分
            daily_action|valuation_summary|估值一句话摘要
            daily_action|link_hint|估值与策略联动提示
            daily_action|risk_flags|风险旗标，逗号分隔
            daily_action|executable_hint|是否可执行提示：1是，0否
            daily_action|reference_price|决策时参考价
            daily_action|stop_loss_price|决策止损价
            daily_action|take_profit_price|决策止盈价
            decision_feature_snapshot|selection_status|入选状态：SELECTED入选，REJECTED淘汰
            decision_feature_snapshot|reject_reason|淘汰原因
            decision_feature_snapshot|rank_no|候选排序名次
            decision_outcome|action_id|操作清单ID
            decision_outcome|feature_snapshot_id|决策特征快照ID
            decision_outcome|entry_date|理论入场交易日
            decision_outcome|entry_price|理论入场价，取入场日首根日线开盘价
            decision_portfolio_snapshot|*|决策运行绑定的组合时点快照
            decision_portfolio_snapshot|id|主键
            decision_portfolio_snapshot|run_id|决策运行ID
            decision_portfolio_snapshot|portfolio_id|组合ID
            decision_portfolio_snapshot|action_date|决策日
            decision_portfolio_snapshot|cash|可用现金
            decision_portfolio_snapshot|market_value|持仓市值
            decision_portfolio_snapshot|total_equity|总权益
            decision_portfolio_snapshot|peak_equity|历史峰值权益
            decision_portfolio_snapshot|drawdown|当前回撤比例
            decision_portfolio_snapshot|exposure_ratio|当前持仓比例
            decision_portfolio_snapshot|market_regime|市场状态
            decision_portfolio_snapshot|exposure_limit|总仓位上限，由市场状态与风控配置共同约束
            decision_portfolio_snapshot|single_stock_limit|单票仓位上限
            decision_portfolio_snapshot|industry_limit|单行业仓位上限
            decision_portfolio_snapshot|atr_stop_multiplier|ATR止损倍数
            decision_portfolio_snapshot|atr_take_multiplier|ATR止盈倍数
            decision_portfolio_snapshot|regime_reason|市场状态判定原因
            decision_portfolio_snapshot|industry_exposure_json|行业暴露JSON
            decision_portfolio_snapshot|holding_payload|持仓明细JSON
            decision_portfolio_snapshot|create_time|创建时间
            decision_portfolio_snapshot|update_time|更新时间
            decision_portfolio_snapshot|deleted|逻辑删除：0未删除，1已删除
            index_bar|*|指数日线行情
            index_bar|id|主键
            index_bar|code|指数内部代码，如CN_SH、US_DJI
            index_bar|name|指数名称
            index_bar|region|市场区域：CN、HK、JP、KR、US
            index_bar|trade_date|交易日
            index_bar|open_price|开盘价
            index_bar|high_price|最高价
            index_bar|low_price|最低价
            index_bar|close_price|收盘价
            index_bar|volume|成交量
            index_bar|amount|成交额
            index_bar|pct_chg|涨跌幅百分比
            index_bar|source|数据来源
            index_bar|create_time|创建时间
            index_bar|update_time|更新时间
            index_bar|deleted|逻辑删除：0未删除，1已删除
            limit_up_pool|*|涨停池日快照
            limit_up_pool|id|主键
            limit_up_pool|trade_date|交易日
            limit_up_pool|code|证券代码
            limit_up_pool|name|证券名称
            limit_up_pool|pct_chg|涨跌幅百分比
            limit_up_pool|latest_price|最新价
            limit_up_pool|amount|成交额
            limit_up_pool|circ_mv|流通市值
            limit_up_pool|turnover_rate|换手率百分比
            limit_up_pool|lianban|连板数，首板为1
            limit_up_pool|first_seal_time|首次封板时间，格式HHMMSS
            limit_up_pool|last_seal_time|最后封板时间，格式HHMMSS
            limit_up_pool|break_count|炸板次数
            limit_up_pool|seal_amount|封板资金
            limit_up_pool|industry|所属行业
            limit_up_pool|theme|展示题材
            limit_up_pool|zt_stats|涨停统计，如5/5
            limit_up_pool|source|数据来源
            limit_up_pool|synced_at|同步时间
            limit_up_pool|create_time|创建时间
            limit_up_pool|update_time|更新时间
            limit_up_pool|deleted|逻辑删除：0未删除，1已删除
            market_briefing_snapshot|*|市场简报日快照
            market_briefing_snapshot|id|主键
            market_briefing_snapshot|trade_date|交易日
            market_briefing_snapshot|stance|市场立场
            market_briefing_snapshot|stance_score|立场评分
            market_briefing_snapshot|data_level|数据等级
            market_briefing_snapshot|payload_json|简报完整JSON
            market_briefing_snapshot|create_time|创建时间
            market_briefing_snapshot|update_time|更新时间
            market_briefing_snapshot|deleted|逻辑删除：0未删除，1已删除
            market_hot|*|多平台热点股票快照
            market_hot|id|主键
            market_hot|source|数据来源：eastmoney、xueqiu、baidu
            market_hot|snapshot_time|快照时间
            market_hot|rank_no|热度排名
            market_hot|code|证券代码
            market_hot|name|证券名称
            market_hot|price|最新价
            market_hot|pct_chg|涨跌幅百分比
            market_hot|heat_score|热度分值
            market_hot|heat_text|热度说明
            market_hot|payload|原始JSON
            market_hot|create_time|创建时间
            market_hot|update_time|更新时间
            market_hot|deleted|逻辑删除：0未删除，1已删除
            market_news|*|市场新闻资讯
            market_news|id|主键
            market_news|source|数据来源：eastmoney、cls、ths、sina、cctv
            market_news|external_id|来源内唯一去重键
            market_news|title|标题
            market_news|summary|摘要
            market_news|content|正文或快讯内容
            market_news|url|原文链接
            market_news|published_at|发布时间
            market_news|related_codes|关联证券代码，逗号分隔
            market_news|sentiment|情感倾向：利好、利空、中性
            market_news|snapshot_time|同步快照时间
            market_news|create_time|创建时间
            market_news|update_time|更新时间
            market_news|deleted|逻辑删除：0未删除，1已删除
            my_holding|*|我的持仓，手动维护
            my_holding|id|主键
            my_holding|code|证券代码
            my_holding|name|证券简称
            my_holding|quantity|持仓数量，单位股
            my_holding|cost_price|成本价
            my_holding|stop_loss|止损价
            my_holding|take_profit|止盈价
            my_holding|note|备注
            my_holding|create_time|创建时间
            my_holding|update_time|更新时间
            my_holding|deleted|逻辑删除：0未删除，1已删除
            portfolio|cash_balance|现金余额
            portfolio_daily|total_equity|总权益，持仓市值加现金
            portfolio_daily|peak_equity|历史峰值权益
            portfolio_daily|drawdown|相对历史峰值的回撤比例
            sector_basic|*|板块基础信息
            sector_basic|id|主键
            sector_basic|code|板块代码，如BK0475
            sector_basic|name|板块名称
            sector_basic|board_type|板块类型：INDUSTRY行业，CONCEPT概念，THEME题材
            sector_basic|source|数据来源
            sector_basic|create_time|创建时间
            sector_basic|update_time|更新时间
            sector_basic|deleted|逻辑删除：0未删除，1已删除
            sector_constituent|*|板块成分股快照
            sector_constituent|id|主键
            sector_constituent|sector_code|板块代码
            sector_constituent|board_type|板块类型：INDUSTRY行业，CONCEPT概念，THEME题材
            sector_constituent|stock_code|成分股代码
            sector_constituent|stock_name|成分股名称
            sector_constituent|pct_chg|涨跌幅百分比
            sector_constituent|latest_price|最新价
            sector_constituent|trade_date|交易日
            sector_constituent|synced_at|同步时间
            sector_constituent|create_time|创建时间
            sector_constituent|update_time|更新时间
            sector_constituent|deleted|逻辑删除：0未删除，1已删除
            sector_quote|*|板块行情日快照
            sector_quote|id|主键
            sector_quote|code|板块代码
            sector_quote|name|板块名称
            sector_quote|board_type|板块类型：INDUSTRY行业，CONCEPT概念，THEME题材
            sector_quote|trade_date|交易日
            sector_quote|pct_chg|当日涨跌幅百分比
            sector_quote|pct_chg_3d|近3日累计涨跌幅百分比
            sector_quote|pct_chg_5d|近5日累计涨跌幅百分比
            sector_quote|net_inflow|资金净流入，单位元
            sector_quote|main_net_inflow|主力净流入，单位元
            sector_quote|amount|成交额，单位元
            sector_quote|up_count|上涨家数
            sector_quote|down_count|下跌家数
            sector_quote|limit_up_count|涨停家数
            sector_quote|max_lianban|最高连板高度
            sector_quote|lead_stock_code|领涨股代码
            sector_quote|lead_stock_name|领涨股名称
            sector_quote|lead_stock_pct|领涨股涨跌幅百分比
            sector_quote|move_reason|涨跌原因摘要
            sector_quote|synced_at|同步时间
            sector_quote|create_time|创建时间
            sector_quote|update_time|更新时间
            sector_quote|deleted|逻辑删除：0未删除，1已删除
            stock_company_profile|*|公司概况，F10基本资料
            stock_company_profile|id|主键
            stock_company_profile|code|证券代码
            stock_company_profile|org_name|公司全称
            stock_company_profile|org_name_en|英文名称
            stock_company_profile|former_name|曾用名
            stock_company_profile|a_code|A股代码
            stock_company_profile|a_name|A股简称
            stock_company_profile|region|所属地区
            stock_company_profile|area_board|地区板块
            stock_company_profile|industry_em|东方财富行业
            stock_company_profile|industry_csrc|证监会行业
            stock_company_profile|board_path|所属行业板块层级路径
            stock_company_profile|concepts|所属概念，逗号分隔
            stock_company_profile|chairman|董事长
            stock_company_profile|legal_person|法人代表
            stock_company_profile|president|总经理
            stock_company_profile|secretary|董事会秘书
            stock_company_profile|control_holder|控股股东
            stock_company_profile|control_ratio|控股股东持股比例
            stock_company_profile|real_controller|实际控制人
            stock_company_profile|real_controller_ratio|实际控制人持股比例
            stock_company_profile|org_form|经营性质
            stock_company_profile|found_date|成立日期
            stock_company_profile|list_date|上市日期
            stock_company_profile|reg_capital|注册资本，单位万元
            stock_company_profile|issue_price|发行价格
            stock_company_profile|employee_num|员工人数
            stock_company_profile|manager_num|管理层人数
            stock_company_profile|main_business|主营业务
            stock_company_profile|org_profile|公司介绍
            stock_company_profile|org_highlight|公司亮点
            stock_company_profile|business_scope|经营范围
            stock_company_profile|website|公司网站
            stock_company_profile|email|电子邮箱
            stock_company_profile|phone|联系电话
            stock_company_profile|fax|传真
            stock_company_profile|office_address|办公地址
            stock_company_profile|reg_address|注册地址
            stock_company_profile|reg_num|统一社会信用代码
            stock_company_profile|trade_market|交易市场
            stock_company_profile|payload|原始扩展字段JSON
            stock_company_profile|source|数据来源
            stock_company_profile|create_time|创建时间
            stock_company_profile|update_time|更新时间
            stock_company_profile|deleted|逻辑删除：0未删除，1已删除
            stock_company_profile|revenue_report_date|主营收入构成报告期
            stock_company_profile|revenue_items|主营收入构成JSON
            stock_company_profile|top_profit_business|利润占比最高的业务
            stock_company_profile|top_profit_ratio|利润占比最高业务的利润占比百分比
            stock_fin_abstract|*|同花顺财务摘要
            stock_fin_abstract|id|主键
            stock_fin_abstract|code|证券代码
            stock_fin_abstract|report_date|报告期
            stock_fin_abstract|net_profit|净利润
            stock_fin_abstract|net_profit_yoy|净利润同比百分比
            stock_fin_abstract|net_profit_excl|扣非净利润
            stock_fin_abstract|net_profit_excl_yoy|扣非净利润同比百分比
            stock_fin_abstract|revenue|营业总收入
            stock_fin_abstract|revenue_yoy|营业总收入同比百分比
            stock_fin_abstract|eps_basic|基本每股收益
            stock_fin_abstract|bps|每股净资产
            stock_fin_abstract|ocfps|每股经营现金流
            stock_fin_abstract|net_margin|销售净利率百分比
            stock_fin_abstract|roe|净资产收益率百分比
            stock_fin_abstract|debt_ratio|资产负债率百分比
            stock_fin_abstract|current_ratio|流动比率
            stock_fin_abstract|quick_ratio|速动比率
            stock_fin_abstract|payload|全量摘要JSON
            stock_fin_abstract|source|数据来源
            stock_fin_abstract|create_time|创建时间
            stock_fin_abstract|update_time|更新时间
            stock_fin_abstract|deleted|逻辑删除：0未删除，1已删除
            stock_fin_indicator|*|财务分析指标，关键字段宽表加全量JSON
            stock_fin_indicator|id|主键
            stock_fin_indicator|code|证券代码
            stock_fin_indicator|report_date|报告期
            stock_fin_indicator|eps|摊薄每股收益
            stock_fin_indicator|eps_weighted|加权每股收益
            stock_fin_indicator|eps_adjusted|调整后每股收益
            stock_fin_indicator|eps_excl|扣非每股收益
            stock_fin_indicator|bps|每股净资产
            stock_fin_indicator|ocfps|每股经营现金流
            stock_fin_indicator|capital_reserve_ps|每股资本公积
            stock_fin_indicator|undistributed_ps|每股未分配利润
            stock_fin_indicator|roe|净资产收益率百分比
            stock_fin_indicator|roa|总资产净利率百分比
            stock_fin_indicator|gross_margin|销售毛利率百分比
            stock_fin_indicator|net_margin|销售净利率百分比
            stock_fin_indicator|operate_margin|营业利润率百分比
            stock_fin_indicator|debt_ratio|资产负债率百分比
            stock_fin_indicator|current_ratio|流动比率
            stock_fin_indicator|quick_ratio|速动比率
            stock_fin_indicator|payload|全量指标JSON
            stock_fin_indicator|source|数据来源
            stock_fin_indicator|create_time|创建时间
            stock_fin_indicator|update_time|更新时间
            stock_fin_indicator|deleted|逻辑删除：0未删除，1已删除
            stock_fin_report_item|*|三大财务报表科目明细
            stock_fin_report_item|id|主键
            stock_fin_report_item|code|证券代码
            stock_fin_report_item|statement_type|报表类型：profit利润表，balance资产负债表，cashflow现金流量表
            stock_fin_report_item|report_date|报告期
            stock_fin_report_item|item_name|科目名称
            stock_fin_report_item|item_value|科目数值
            stock_fin_report_item|item_value_text|科目原始文本
            stock_fin_report_item|source|数据来源
            stock_fin_report_item|create_time|创建时间
            stock_fin_report_item|update_time|更新时间
            stock_fin_report_item|deleted|逻辑删除：0未删除，1已删除
            sync_job|*|数据同步任务运行记录
            sync_job|id|主键
            sync_job|task_type|任务类型编码
            sync_job|task_name|任务名称
            sync_job|status|状态：PENDING、RUNNING、SUCCESS、PARTIAL、FAILED、CANCELLED
            sync_job|params_json|启动参数JSON
            sync_job|progress_pct|进度百分比，0到100
            sync_job|done_items|已完成条目数
            sync_job|total_items|总条目数
            sync_job|message|状态说明
            sync_job|log_tail|日志尾部
            sync_job|exit_code|进程退出码
            sync_job|pid|操作系统进程号
            sync_job|started_at|开始时间
            sync_job|finished_at|结束时间
            sync_job|create_time|创建时间
            sync_job|update_time|更新时间
            sync_job|deleted|逻辑删除：0未删除，1已删除
            sys_menu|id|主键
            sys_menu|name|权限名称
            sys_menu|title|标题
            sys_menu|code|权限编码
            sys_menu|parent_id|父级权限ID，0为根节点
            sys_menu|type|权限类型：1菜单，2按钮，3页面
            sys_menu|status|状态：1正常，2禁用
            sys_menu|level|层级
            sys_menu|sort|排序，数字越小越靠前
            sys_menu|url|菜单或按钮链接地址
            sys_menu|icon|菜单或按钮图标
            sys_menu|open_type|打开方式：1当前页，2新标签
            sys_menu|path|路由地址
            sys_menu|component|组件路径
            sys_menu|query_param|路由参数
            sys_menu|is_frame|是否外链：0否，1是
            sys_menu|is_cache|是否缓存：0否，1是
            sys_menu|is_visible|是否显示：0否，1是
            sys_menu|remark|备注
            sys_menu|create_user_id|创建人ID
            sys_menu|update_user_id|更新人ID
            sys_menu|create_time|创建时间
            sys_menu|update_time|更新时间
            sys_menu|is_delete|逻辑删除：0未删除，1已删除
            sys_role|id|主键
            sys_role|code|角色编码
            sys_role|name|角色名称
            sys_role|is_system|是否系统内置角色：0否，1是
            sys_role|status|状态：1启用，2禁用
            sys_role|remark|角色描述
            sys_role|create_user_id|创建人ID
            sys_role|update_user_id|更新人ID
            sys_role|create_time|创建时间
            sys_role|update_time|更新时间
            sys_role|is_delete|逻辑删除：0未删除，1已删除
            sys_role_menu|id|主键
            sys_role_menu|role_id|角色ID，关联sys_role
            sys_role_menu|menu_id|权限ID，关联sys_menu
            sys_role_menu|create_user_id|创建人ID
            sys_role_menu|update_user_id|更新人ID
            sys_role_menu|create_time|创建时间
            sys_role_menu|update_time|更新时间
            sys_role_menu|is_delete|逻辑删除：0未删除，1已删除
            sys_user|id|主键
            sys_user|nick_name|昵称
            sys_user|real_name|真实姓名
            sys_user|sex|性别：1男，2女
            sys_user|email|邮箱
            sys_user|avatar|头像地址
            sys_user|register_time|注册时间
            sys_user|last_login_ip|最近登录IP
            sys_user|last_login_time|最近登录时间
            sys_user|status|状态：1启用，2禁用
            sys_user|remark|备注
            sys_user|create_user_id|创建人ID
            sys_user|update_user_id|更新人ID
            sys_user|create_time|创建时间
            sys_user|update_time|更新时间
            sys_user|is_delete|逻辑删除：0未删除，1已删除
            sys_user_role|id|主键
            sys_user_role|user_id|用户ID，关联sys_user
            sys_user_role|role_id|角色ID，关联sys_role
            sys_user_role|create_user_id|创建人ID
            sys_user_role|update_user_id|更新人ID
            sys_user_role|create_time|创建时间
            sys_user_role|update_time|更新时间
            sys_user_role|is_delete|逻辑删除：0未删除，1已删除
            """;

    /**
     * 按表生成并执行补注释语句。
     *
     * @param context Flyway迁移上下文
     * @throws Exception SQL执行失败
     */
    @Override
    public void migrate(Context context) throws Exception {
        Connection connection = context.getConnection();
        try (Statement statement = connection.createStatement()) {
            for (String sql : buildStatements(connection)) {
                statement.execute(sql);
            }
        }
    }

    /**
     * 读取当前库结构，生成只补充空注释的 ALTER 语句。
     *
     * @param connection 数据库连接
     * @return 每张表最多一条 ALTER 语句
     * @throws SQLException 元数据读取失败
     */
    static List<String> buildStatements(Connection connection) throws SQLException {
        List<String> statements = new ArrayList<>();
        for (Map.Entry<String, Map<String, String>> entry : parseCatalog().entrySet()) {
            String table = entry.getKey();
            Map<String, String> comments = entry.getValue();
            List<String> clauses = new ArrayList<>();
            String tableClause = null;
            boolean tableExists = false;
            try (PreparedStatement query = connection.prepareStatement("""
                    SELECT t1.table_comment
                    FROM information_schema.tables t1
                    WHERE t1.table_schema = DATABASE()
                      AND t1.table_name = ?
                      AND t1.table_type = 'BASE TABLE'
                    """)) {
                query.setString(1, table);
                try (ResultSet rs = query.executeQuery()) {
                    if (rs.next()) {
                        tableExists = true;
                        String tableComment = comments.get(TABLE_MARKER);
                        if (tableComment != null && isBlank(rs.getString(1))) {
                            tableClause = "COMMENT = " + quote(tableComment);
                        }
                    }
                }
            }
            if (!tableExists) {
                continue;
            }
            try (PreparedStatement query = connection.prepareStatement("""
                    SELECT t1.column_name, t1.column_type, t1.data_type, t1.is_nullable, t1.column_default,
                           t1.extra, t1.character_set_name, t1.collation_name, t1.generation_expression
                    FROM information_schema.columns t1
                    WHERE t1.table_schema = DATABASE()
                      AND t1.table_name = ?
                      AND (t1.column_comment IS NULL OR t1.column_comment = '')
                    ORDER BY t1.ordinal_position
                    """)) {
                query.setString(1, table);
                try (ResultSet rs = query.executeQuery()) {
                    while (rs.next()) {
                        String column = rs.getString("column_name");
                        String comment = comments.get(column);
                        if (comment == null) {
                            continue;
                        }
                        clauses.add("MODIFY COLUMN " + column + " " + columnDefinition(
                                        table + "." + column,
                                        rs.getString("column_type"),
                                        rs.getString("data_type"),
                                        "YES".equals(rs.getString("is_nullable")),
                                        rs.getString("column_default"),
                                        rs.getString("extra"),
                                        rs.getString("character_set_name"),
                                        rs.getString("collation_name"),
                                        rs.getString("generation_expression"),
                                        comment));
                    }
                }
            }
            if (tableClause != null) {
                clauses.add(tableClause);
            }
            if (!clauses.isEmpty()) {
                statements.add("ALTER TABLE " + table + " " + String.join(", ", clauses));
            }
        }
        return statements;
    }

    /**
     * 按 information_schema 中的现有定义重建字段定义并附加注释。
     *
     * @param location   表名.字段名，用于错误信息
     * @param columnType 完整字段类型
     * @param dataType   基础数据类型
     * @param nullable   是否允许为空
     * @param defaultValue 默认值
     * @param extra      附加属性
     * @param charset    字符集
     * @param collation  排序规则
     * @param generation 生成列表达式
     * @param comment    注释
     * @return 字段定义片段
     */
    static String columnDefinition(String location, String columnType, String dataType, boolean nullable,
                                   String defaultValue, String extra, String charset, String collation,
                                   String generation, String comment) {
        if (!isBlank(generation)) {
            throw new IllegalStateException("生成列不在自动补注释范围内: " + location);
        }
        if ("bit".equalsIgnoreCase(dataType) && defaultValue != null) {
            throw new IllegalStateException("BIT默认值不在自动补注释范围内: " + location);
        }
        String remainingExtra = extra == null ? "" : extra;
        boolean defaultGenerated = remainingExtra.contains("DEFAULT_GENERATED");
        remainingExtra = remainingExtra.replace("DEFAULT_GENERATED", "");
        boolean autoIncrement = remainingExtra.toLowerCase().contains("auto_increment");
        remainingExtra = remainingExtra.replaceAll("(?i)auto_increment", "");
        String onUpdate = null;
        Matcher onUpdateMatcher = ON_UPDATE.matcher(remainingExtra);
        if (onUpdateMatcher.find()) {
            onUpdate = "ON UPDATE CURRENT_TIMESTAMP" + (onUpdateMatcher.group(1) == null ? "" : onUpdateMatcher.group(1));
            remainingExtra = onUpdateMatcher.replaceAll("");
        }
        if (!remainingExtra.isBlank()) {
            throw new IllegalStateException("未识别的字段属性 " + extra + ": " + location);
        }

        StringBuilder sql = new StringBuilder(columnType);
        if (charset != null && collation != null) {
            sql.append(" CHARACTER SET ").append(charset).append(" COLLATE ").append(collation);
        }
        sql.append(nullable ? " NULL" : " NOT NULL");
        if (defaultValue != null) {
            sql.append(" DEFAULT ");
            if (defaultGenerated) {
                sql.append(CURRENT_TIMESTAMP.matcher(defaultValue).matches() ? defaultValue : "(" + defaultValue + ")");
            } else {
                sql.append(quote(defaultValue));
            }
        }
        if (autoIncrement) {
            sql.append(" AUTO_INCREMENT");
        }
        if (onUpdate != null) {
            sql.append(' ').append(onUpdate);
        }
        sql.append(" COMMENT ").append(quote(comment));
        return sql.toString();
    }

    /**
     * 解析注释目录。
     *
     * @return 表名到字段注释的映射，保持目录顺序
     */
    static Map<String, Map<String, String>> parseCatalog() {
        Map<String, Map<String, String>> catalog = new LinkedHashMap<>();
        for (String line : CATALOG.strip().split("\n")) {
            String[] parts = line.strip().split("\\|", 3);
            if (parts.length != 3 || !IDENTIFIER.matcher(parts[0]).matches()
                    || !(TABLE_MARKER.equals(parts[1]) || IDENTIFIER.matcher(parts[1]).matches())
                    || parts[2].isBlank()) {
                throw new IllegalStateException("注释目录格式错误: " + line);
            }
            Map<String, String> columns = catalog.computeIfAbsent(parts[0], key -> new LinkedHashMap<>());
            if (columns.put(parts[1], parts[2]) != null) {
                throw new IllegalStateException("注释目录重复: " + line);
            }
        }
        return catalog;
    }

    private static String quote(String value) {
        return "'" + value.replace("\\", "\\\\").replace("'", "''") + "'";
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
