#!/usr/bin/env python3
"""
新浪财经板块与资金流接口，作为东财 push2 被拒时的降级源。

- 行业板块：newSinaHy.php，代码形如 new_blhy
- 概念板块：newFLJK.php?param=class，代码形如 gn_hwqc
- 板块成分：Market_Center.getHQNodeData?node=<板块代码>
- 板块资金流：MoneyFlow.ssl_bkzj_bk（fenlei 0 行业 / 1 概念）
- 个股资金流：MoneyFlow.ssl_bkzj_ssggzj，r0 为新浪口径的「主力」，无超大/大/中/小单拆分

比率类字段新浪给小数，这里统一转成百分数；金额单位均为元。
"""

from __future__ import annotations

import json
import re
import time
import urllib.parse
import urllib.request
from decimal import Decimal, InvalidOperation
from typing import Any, Dict, List, Optional

SOURCE = "sina"
JSON_API = "https://vip.stock.finance.sina.com.cn/quotes_service/api/json_v2.php"
INDUSTRY_URL = "https://vip.stock.finance.sina.com.cn/q/view/newSinaHy.php"
CONCEPT_URL = "https://money.finance.sina.com.cn/q/view/newFLJK.php?param=class"
HEADERS = {"User-Agent": "Mozilla/5.0", "Referer": "https://finance.sina.com.cn/"}
HUNDRED = Decimal("100")


def _get(url: str, timeout: int = 20, retries: int = 3) -> str:
    req = urllib.request.Request(url, headers=HEADERS)
    last: Optional[Exception] = None
    for attempt in range(1, retries + 1):
        try:
            with urllib.request.urlopen(req, timeout=timeout) as resp:
                raw = resp.read()
            for enc in ("utf-8", "gbk"):
                try:
                    return raw.decode(enc)
                except UnicodeDecodeError:
                    continue
            return raw.decode("gbk", "ignore")
        except Exception as ex:  # noqa: BLE001
            last = ex
            time.sleep(1.5 * attempt)
    raise RuntimeError(f"新浪请求失败 {url}: {last}")


def _json_api(method: str, params: Dict[str, Any]) -> Any:
    url = f"{JSON_API}/{method}?{urllib.parse.urlencode(params)}"
    body = _get(url).strip()
    if not body or body == "null":
        return []
    return json.loads(body)


def num(v: Any) -> Optional[Decimal]:
    if v is None:
        return None
    text = str(v).strip()
    if text in ("", "-", "--", "null", "None"):
        return None
    try:
        return Decimal(text)
    except InvalidOperation:
        return None


def ratio_to_pct(v: Any) -> Optional[Decimal]:
    d = num(v)
    return None if d is None else (d * HUNDRED).quantize(Decimal("0.0001"))


def pure_code(symbol: Any) -> Optional[str]:
    m = re.search(r"(\d{6})$", str(symbol or ""))
    return m.group(1) if m else None


def _parse_board_var(body: str) -> List[Dict[str, Any]]:
    """解析 var X = {"new_blhy":"new_blhy,玻璃行业,19,均价,涨跌额,涨跌幅%,成交量,成交额,领涨代码,领涨涨幅%,领涨价,领涨涨跌额,领涨名称",...}"""
    start = body.find("{")
    end = body.rfind("}")
    if start < 0 or end <= start:
        raise RuntimeError("新浪板块列表格式异常")
    data = json.loads(body[start : end + 1])
    rows: List[Dict[str, Any]] = []
    for value in data.values():
        p = str(value).split(",")
        if len(p) < 13 or not p[0] or not p[1]:
            continue
        rows.append(
            {
                "code": p[0].strip(),
                "name": p[1].strip(),
                "pct_chg": num(p[5]),
                "amount": num(p[7]),
                "net_inflow": None,
                "up_count": None,
                "down_count": None,
                "lead_stock_code": pure_code(p[8]),
                "lead_stock_name": p[12].strip() or None,
                "lead_stock_pct": num(p[9]),
            }
        )
    return rows


def fetch_board_spot(board_type: str) -> List[Dict[str, Any]]:
    """board_type: INDUSTRY / CONCEPT（THEME 与 CONCEPT 同源）。返回结构与 sync_sector 东财行一致。"""
    url = INDUSTRY_URL if board_type == "INDUSTRY" else CONCEPT_URL
    rows = _parse_board_var(_get(url))
    flow = fetch_board_fund_flow(board_type)
    for r in rows:
        if r["code"] in flow:
            r["net_inflow"] = flow[r["code"]]
    return rows


def fetch_board_fund_flow(board_type: str) -> Dict[str, Decimal]:
    """板块代码 -> 净流入（元）。失败返回空，不阻断行情入库。"""
    fenlei = 0 if board_type == "INDUSTRY" else 1
    out: Dict[str, Decimal] = {}
    try:
        for page in range(1, 20):
            items = _json_api(
                "MoneyFlow.ssl_bkzj_bk",
                {"page": page, "num": 100, "sort": "netamount", "asc": 0, "fenlei": fenlei},
            )
            if not items:
                break
            for it in items:
                v = num(it.get("netamount"))
                if it.get("category") and v is not None:
                    out[str(it["category"])] = v
            if len(items) < 100:
                break
            time.sleep(0.3)
    except Exception as ex:  # noqa: BLE001
        print(f"新浪板块资金流跳过：{ex}")
    return out


def fetch_constituents(sector_code: str, sleep_s: float = 0.3) -> List[Dict[str, Any]]:
    node = sector_code.lower()
    rows: List[Dict[str, Any]] = []
    for page in range(1, 50):
        items = _json_api(
            "Market_Center.getHQNodeData",
            {"page": page, "num": 100, "sort": "symbol", "asc": 1, "node": node},
        )
        if not items:
            break
        for it in items:
            code = pure_code(it.get("code") or it.get("symbol"))
            if not code:
                continue
            rows.append(
                {
                    "stock_code": code,
                    "stock_name": str(it.get("name") or "").strip() or None,
                    "pct_chg": num(it.get("changepercent")),
                    "latest_price": num(it.get("trade")),
                }
            )
        if len(items) < 100:
            break
        time.sleep(sleep_s)
    return rows


def fetch_stock_fund_flow(sleep_s: float = 0.3) -> List[Dict[str, Any]]:
    """全市场个股资金流（当日）。只有主力口径，超大/大/中/小单为空。"""
    rows: List[Dict[str, Any]] = []
    seen = set()
    for page in range(1, 200):
        items = _json_api(
            "MoneyFlow.ssl_bkzj_ssggzj",
            {"page": page, "num": 100, "sort": "symbol", "asc": 1, "bankuai": "", "shichang": ""},
        )
        if not items:
            break
        for it in items:
            code = pure_code(it.get("symbol"))
            name = str(it.get("name") or "").strip()
            if not code or not name or code in seen:
                continue
            seen.add(code)
            rows.append(
                {
                    "code": code,
                    "name": name,
                    "pct_chg": ratio_to_pct(it.get("changeratio")),
                    "main_net_inflow": num(it.get("r0_net")),
                    "main_net_inflow_pct": ratio_to_pct(it.get("r0_ratio")),
                    "super_large_net_inflow": None,
                    "large_net_inflow": None,
                    "medium_net_inflow": None,
                    "small_net_inflow": None,
                }
            )
        if len(items) < 100:
            break
        time.sleep(sleep_s)
    return rows
