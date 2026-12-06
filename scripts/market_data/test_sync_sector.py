import unittest
from decimal import Decimal
import sys
import types
import unittest.mock
from unittest.mock import patch

pymysql_stub = types.ModuleType("pymysql")
pymysql_cursors_stub = types.ModuleType("pymysql.cursors")
pymysql_cursors_stub.DictCursor = object
pymysql_stub.cursors = pymysql_cursors_stub
sys.modules.setdefault("pymysql", pymysql_stub)
sys.modules.setdefault("pymysql.cursors", pymysql_cursors_stub)

import sync_sector


class SyncSectorConstituentTest(unittest.TestCase):

    def test_fetch_constituents_prefers_direct_eastmoney_client(self):
        expected = [{
            "stock_code": "300313",
            "stock_name": "天山生物",
            "pct_chg": Decimal("20.02"),
            "latest_price": Decimal("10.73"),
        }]

        with patch.object(sync_sector, "_fetch_em_constituents", return_value=expected) as direct_fetch:
            result = sync_sector.fetch_constituents("INDUSTRY", "BK1510", "其他养殖")

        self.assertEqual(expected, result)
        direct_fetch.assert_called_once_with("BK1510")

    def test_parse_direct_constituent_fields(self):
        result = sync_sector._constituent_row_from_em_item({
            "f2": 10.73,
            "f3": 20.02,
            "f12": "300313",
            "f14": "天山生物",
        })

        self.assertEqual("300313", result["stock_code"])
        self.assertEqual("天山生物", result["stock_name"])
        self.assertEqual(Decimal("10.73"), result["latest_price"])
        self.assertEqual(Decimal("20.02"), result["pct_chg"])

    def test_direct_constituent_parser_rejects_non_stock_codes(self):
        result = sync_sector._constituent_row_from_em_item({
            "f2": 36.0,
            "f3": 300.0,
            "f12": "MO2608-C-8100",
            "f14": "中证1000购26年8月8100",
        })

        self.assertIsNone(result)


    def test_fetch_constituents_routes_sina_codes_to_sina(self):
        import sina_market

        with patch.object(sina_market, "fetch_constituents", return_value=[]) as sina_fetch, \
                patch.object(sync_sector, "_fetch_em_constituents") as em_fetch:
            sync_sector.fetch_constituents("INDUSTRY", "new_blhy", "玻璃行业")

        sina_fetch.assert_called_once_with("new_blhy")
        em_fetch.assert_not_called()

    def test_sync_cons_types_reports_failed_boards(self):
        conn = unittest.mock.MagicMock()
        metas = [("new_a", "A", "INDUSTRY"), ("new_b", "B", "INDUSTRY")]

        def fake_fetch(bt, code, name):
            if code == "new_b":
                raise RuntimeError("blocked")
            return [{"stock_code": "600000"}]

        with patch.object(sync_sector, "resolve_trade_date", return_value=None), \
                patch.object(sync_sector, "resolve_sector_meta", return_value=metas), \
                patch.object(sync_sector, "fetch_constituents", side_effect=fake_fetch), \
                patch.object(sync_sector, "replace_constituents", return_value=1):
            result, failed = sync_sector.sync_cons_types(conn, ["INDUSTRY"], [], 0, None)

        self.assertEqual({"INDUSTRY": 1}, result)
        self.assertEqual(["INDUSTRY/new_b"], failed)
        conn.rollback.assert_called_once()


if __name__ == "__main__":
    unittest.main()


class SyncSectorClistBlockedTest(unittest.TestCase):

    def setUp(self):
        sync_sector._em_clist_blocked = False

    def tearDown(self):
        sync_sector._em_clist_blocked = False

    def test_connection_refused_tries_each_host_once_then_marks_blocked(self):
        import requests

        get = unittest.mock.Mock(side_effect=requests.exceptions.ConnectionError("Remote end closed"))
        with patch("requests.Session.get", get), patch.object(sync_sector.time, "sleep") as sleep:
            with self.assertRaises(sync_sector.EmClistBlockedError):
                sync_sector._fetch_em_clist("m:90+t:3")
        self.assertEqual(get.call_count, len(sync_sector.EM_CLIST_HOSTS))
        sleep.assert_not_called()
        self.assertTrue(sync_sector._em_clist_blocked)

        get.reset_mock()
        with self.assertRaises(sync_sector.EmClistBlockedError):
            sync_sector._fetch_em_clist("m:90+t:3")
        get.assert_not_called()

    def test_blocked_skips_akshare_and_uses_sina(self):
        sina_stub = types.ModuleType("sina_market")
        sina_stub.SOURCE = "sina"
        sina_stub.fetch_board_spot = lambda board_type: [{"code": "gn_x", "name": "概念X"}]
        akshare_stub = types.ModuleType("akshare")
        akshare_stub.stock_board_concept_name_em = unittest.mock.Mock()
        blocked = sync_sector.EmClistBlockedError("refused")
        with patch.object(sync_sector, "_fetch_em_clist", side_effect=blocked), \
                patch.dict(sys.modules, {"sina_market": sina_stub, "akshare": akshare_stub}):
            rows = sync_sector.fetch_board_spot("CONCEPT")
        akshare_stub.stock_board_concept_name_em.assert_not_called()
        self.assertEqual(rows[0]["source"], "sina")
