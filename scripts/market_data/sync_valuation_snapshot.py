#!/usr/bin/env python3
"""
腾讯批量行情 → stock_basic 最新价、涨跌幅、PE（TTM/动态/静态）、PB、总市值、流通市值。

一次请求最多 60 只，全市场约 100 次请求。只更新 stock_basic 已有代码，取不到的字段保留原值。
腾讯字段：3 现价、30 行情时间、32 涨跌幅%、39 PE TTM、44 流通市值(亿)、45 总市值(亿)、
46 PB、52 动态 PE、53 静态 PE。市值按元入库，与后端 StockQuoteClient 一致。

示例：
  python sync_valuation_snapshot.py
  python sync_valuation_snapshot.py --codes 000006,600519
"""

from __future__ import annotations

import argparse
import os
import time
import urllib.request
from datetime import datetime
from decimal import Decimal, InvalidOperation
from pathlib import Path
from typing import Dict, List, Optional

import pymysql
from pymysql.cursors import DictCursor

try:
    from dotenv import load_dotenv
except ImportError:
    load_dotenv = None

ROOT = Path(__file__).resolve().parent
TENCENT_URL = "https://qt.gtimg.cn/q="
BATCH = 60
YI = Decimal("100000000")


def db():
    if load_dotenv:
        load_dotenv(ROOT / ".env")
    return pymysql.connect(
        host=os.getenv("MYSQL_HOST", "127.0.0.1"),
        port=int(os.getenv("MYSQL_PORT", "3306")),
        user=os.getenv("MYSQL_USER", "root"),
        password=os.getenv("MYSQL_PASSWORD", "apex123"),
        database=os.getenv("MYSQL_DB", "apex"),
        charset="utf8mb4",
        cursorclass=DictCursor,
        autocommit=True,
        connect_timeout=15,
        read_timeout=120,
        write_timeout=120,
    )


def tencent_symbol(code: str) -> str:
    if code.startswith(("6", "9")) and not code.startswith("92"):
        return "sh" + code
    if code.startswith(("4", "8", "92")):
        return "bj" + code
    return "sz" + code


def num(text: Optional[str]) -> Optional[Decimal]:
    if text is None or text.strip() in ("", "-", "--"):
        return None
    try:
        return Decimal(text.strip())
    except InvalidOperation:
        return None


def yi_to_yuan(text: Optional[str]) -> Optional[Decimal]:
    v = num(text)
    return None if v is None else (v * YI).quantize(Decimal("0.01"))


def parse_line(line: str) -> Optional[Dict]:
    start, end = line.find('"'), line.rfind('"')
    if start < 0 or end <= start:
        return None
    p = line[start + 1 : end].split("~")
    if len(p) < 54 or not p[2]:
        return None
    price = num(p[3])
    quote_time = None
    if len(p[30]) >= 14:
        try:
            quote_time = datetime.strptime(p[30][:14], "%Y%m%d%H%M%S")
        except ValueError:
            pass
    return {
        "code": p[2],
        # 停牌时现价为 0，不覆盖原值
        "latest_price": price if price and price > 0 else None,
        "pct_chg": num(p[32]) if price and price > 0 else None,
        "pe_ttm": num(p[39]),
        "circ_mv": yi_to_yuan(p[44]),
        "total_mv": yi_to_yuan(p[45]),
        "pb": num(p[46]),
        "pe_dynamic": num(p[52]),
        "pe_static": num(p[53]),
        "quote_time": quote_time,
    }


def fetch_batch(codes: List[str], retries: int = 3) -> List[Dict]:
    url = TENCENT_URL + ",".join(tencent_symbol(c) for c in codes)
    req = urllib.request.Request(url, headers={"Referer": "https://gu.qq.com/", "User-Agent": "Mozilla/5.0"})
    last = None
    for attempt in range(1, retries + 1):
        try:
            with urllib.request.urlopen(req, timeout=20) as resp:
                body = resp.read().decode("gbk", "ignore")
            return [r for r in (parse_line(l) for l in body.split(";")) if r]
        except Exception as ex:  # noqa: BLE001
            last = ex
            time.sleep(2 * attempt)
    raise RuntimeError(f"腾讯行情请求失败：{last}")


UPDATE_SQL = """
UPDATE stock_basic SET
  latest_price = COALESCE(%(latest_price)s, latest_price),
  pct_chg      = COALESCE(%(pct_chg)s, pct_chg),
  pe_ttm       = COALESCE(%(pe_ttm)s, pe_ttm),
  pe_dynamic   = COALESCE(%(pe_dynamic)s, pe_dynamic),
  pe_static    = COALESCE(%(pe_static)s, pe_static),
  pb           = COALESCE(%(pb)s, pb),
  total_mv     = COALESCE(%(total_mv)s, total_mv),
  circ_mv      = COALESCE(%(circ_mv)s, circ_mv),
  quote_time   = COALESCE(%(quote_time)s, quote_time),
  source       = 'tencent',
  update_time  = NOW()
WHERE code = %(code)s AND deleted = 0
"""


def main():
    ap = argparse.ArgumentParser(description="批量同步 stock_basic 行情与估值快照")
    ap.add_argument("--codes", default="", help="逗号分隔代码，默认 stock_basic 全部")
    ap.add_argument("--sleep", type=float, default=0.3, help="每批间隔秒")
    args = ap.parse_args()

    conn = db()
    codes = [c.strip() for c in args.codes.split(",") if c.strip()]
    if not codes:
        with conn.cursor() as cur:
            cur.execute("SELECT code FROM stock_basic WHERE deleted = 0 ORDER BY code")
            codes = [r["code"] for r in cur.fetchall()]
    print(f"待同步 {len(codes)} 只，每批 {BATCH} 只")

    ok = miss = fail_batches = 0
    for i in range(0, len(codes), BATCH):
        chunk = codes[i : i + BATCH]
        try:
            rows = fetch_batch(chunk)
        except Exception as ex:  # noqa: BLE001
            fail_batches += 1
            print(f"[{i + len(chunk)}/{len(codes)}] 批次失败，首只={chunk[0]}，异常={ex}")
            continue
        got = {r["code"] for r in rows}
        with conn.cursor() as cur:
            for r in rows:
                cur.execute(UPDATE_SQL, r)
        ok += len(rows)
        miss += len([c for c in chunk if c not in got])
        print(f"[{i + len(chunk)}/{len(codes)}] 写入 {len(rows)} 只")
        time.sleep(args.sleep)
    conn.close()
    print(f"完成：成功数={ok}，无行情数={miss}，失败批次={fail_batches}")


if __name__ == "__main__":
    main()
