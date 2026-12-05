package db.migration;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 补齐表与字段注释迁移测试。
 */
class FillMissingSchemaCommentsMigrationTest {

    /**
     * 验证注释目录可解析且覆盖关键表。
     */
    @Test
    void parsesCatalogWithTableAndColumnComments() {
        Map<String, Map<String, String>> catalog = V59__Fill_missing_schema_comments.parseCatalog();

        assertEquals("59", new V59__Fill_missing_schema_comments().getVersion().getVersion());
        assertEquals("数据同步任务运行记录", catalog.get("sync_job").get(V59__Fill_missing_schema_comments.TABLE_MARKER));
        assertEquals("主键", catalog.get("index_bar").get("id"));
        assertTrue(catalog.get("sys_user").containsKey("is_delete"));
    }

    /**
     * 验证自增主键、时间默认值和更新时间定义原样保留。
     */
    @Test
    void rebuildsColumnDefinitionsWithoutChangingSemantics() {
        assertEquals("bigint NOT NULL AUTO_INCREMENT COMMENT '主键'",
                V59__Fill_missing_schema_comments.columnDefinition("t.id", "bigint", "bigint", false, null,
                        "auto_increment", null, null, "", "主键"));
        assertEquals("datetime NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间'",
                V59__Fill_missing_schema_comments.columnDefinition("t.update_time", "datetime", "datetime", false,
                        "CURRENT_TIMESTAMP", "DEFAULT_GENERATED on update CURRENT_TIMESTAMP", null, null, "",
                        "更新时间"));
        assertEquals("varchar(32) CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci NOT NULL DEFAULT 'akshare' COMMENT '数据来源'",
                V59__Fill_missing_schema_comments.columnDefinition("t.source", "varchar(32)", "varchar", false,
                        "akshare", "", "utf8mb4", "utf8mb4_0900_ai_ci", "", "数据来源"));
        assertEquals("decimal(16,4) NULL COMMENT '成本价'",
                V59__Fill_missing_schema_comments.columnDefinition("t.cost_price", "decimal(16,4)", "decimal", true,
                        null, "", null, null, null, "成本价"));
        assertEquals("json NULL DEFAULT (json_array()) COMMENT 'x''y'",
                V59__Fill_missing_schema_comments.columnDefinition("t.payload", "json", "json", true,
                        "json_array()", "DEFAULT_GENERATED", null, null, "", "x'y"));
    }

    /**
     * 验证无法安全重建的字段属性直接失败，避免静默改变结构。
     */
    @Test
    void rejectsUnsupportedColumnAttributes() {
        assertThrows(IllegalStateException.class, () -> V59__Fill_missing_schema_comments.columnDefinition(
                "t.v", "int", "int", true, null, "VIRTUAL GENERATED", null, null, "a + 1", "生成列"));
        assertThrows(IllegalStateException.class, () -> V59__Fill_missing_schema_comments.columnDefinition(
                "t.v", "int", "int", true, null, "INVISIBLE", null, null, "", "不可见列"));
    }
}
