import unittest
from decimal import Decimal
from unittest.mock import patch

import sina_market


class SinaMarketTest(unittest.TestCase):

    def test_parse_board_var(self):
        body = (
            'var S_Finance_bankuai_sinaindustry = {"new_blhy":"new_blhy,玻璃行业,19,12.58,-0.77,-5.743,'
            '553260162,9594229870,sh600529,-1.976,17.360,-0.350,山东药玻"}'
        )
        rows = sina_market._parse_board_var(body)
        self.assertEqual(1, len(rows))
        row = rows[0]
        self.assertEqual("new_blhy", row["code"])
        self.assertEqual("玻璃行业", row["name"])
        self.assertEqual(Decimal("-5.743"), row["pct_chg"])
        self.assertEqual(Decimal("9594229870"), row["amount"])
        self.assertEqual("600529", row["lead_stock_code"])
        self.assertEqual("山东药玻", row["lead_stock_name"])
        self.assertEqual(Decimal("-1.976"), row["lead_stock_pct"])

    def test_stock_fund_flow_converts_ratios_to_percent(self):
        page = [{
            "symbol": "sh600519", "name": "贵州茅台", "changeratio": "0.0215421",
            "r0_net": "1906379514.94", "r0_ratio": "0.22447604",
        }]
        with patch.object(sina_market, "_json_api", side_effect=[page]), \
                patch.object(sina_market.time, "sleep"):
            rows = sina_market.fetch_stock_fund_flow()
        self.assertEqual(1, len(rows))
        self.assertEqual("600519", rows[0]["code"])
        self.assertEqual(Decimal("2.1542"), rows[0]["pct_chg"])
        self.assertEqual(Decimal("22.4476"), rows[0]["main_net_inflow_pct"])
        self.assertIsNone(rows[0]["large_net_inflow"])


if __name__ == "__main__":
    unittest.main()
