#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""把王小二 TVBox 配置里的直播线路并入现有频道包。

只接 `lives` 段，不接 `sites` 点播段；只保留频道别名表能识别的电视台，
每个台最多补 2 条测活线路，避免把 262 条原始线路全塞进包。
"""

from __future__ import annotations

import concurrent.futures as futures
import json
import pathlib
import re
import sys

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))

import build_pack
from sources_pipeline.channels import KIDS_CHANNELS, display_name, extinf_line, standard_name
from sources_pipeline.common import ASSETS, DIST, FM_RAW
from sources_pipeline.parsing import fetch, parse, parse_tvbox_lives

TVBOX_URL = "https://9280.kstore.vip/newwex.json"
MAX_NEW_LINES_PER_CHANNEL = 1
MAX_LATENCY_MS = 1500


def load_existing(path: pathlib.Path) -> tuple[str, list[str]]:
    lines = path.read_text(encoding="utf-8").splitlines()
    header = lines[0]
    blocks: list[str] = []
    cur: list[str] = []
    for line in lines[1:]:
        if not line.strip():
            continue
        if line.startswith("#EXTINF"):
            if cur:
                blocks.append("\n".join(cur))
            cur = [line]
        elif cur:
            cur.append(line)
    if cur:
        blocks.append("\n".join(cur))
    return header, blocks


def block_name(block: str) -> str:
    first = block.splitlines()[0]
    return first.split(",")[-1].strip() if "," in first else first


def block_std(block: str) -> str:
    m = re.search(r'tvg-id="(.*?)"', block.splitlines()[0])
    return m.group(1) if m else ""


def block_group(block: str) -> str:
    m = re.search(r'group-title="(.*?)"', block.splitlines()[0])
    return m.group(1) if m else ""


def insert_block(blocks: list[str], block: str) -> None:
    """同频道插到该频道最后一条之后；新频道插到同分组末尾。"""
    name = block_name(block)
    same = [i for i, b in enumerate(blocks) if block_name(b) == name]
    if same:
        blocks.insert(same[-1] + 1, block)
        return
    group = block_group(block)
    same_group = [i for i, b in enumerate(blocks) if block_group(b) == group]
    if same_group:
        blocks.insert(same_group[-1] + 1, block)
    else:
        blocks.append(block)


def collect_candidates() -> tuple[list[dict], dict[str, int]]:
    config = fetch(TVBOX_URL, timeout=30)
    lives = parse_tvbox_lives(config)
    items: list[dict] = []
    seen: set[str] = set()
    live_stats: dict[str, int] = {}
    for live in lives:
        try:
            text = fetch(live["url"], timeout=30, user_agent=live.get("ua") or None)
        except Exception as exc:  # noqa: BLE001
            print(f"  [警告] {live['name']} 拉取失败：{exc}")
            continue
        parsed = parse(text)
        kept = 0
        for item in parsed:
            std = standard_name(item["raw_name"]) or standard_name(item.get("tvg_name", ""))
            if not std or not item.get("url") or item["url"] in seen:
                continue
            item["std"] = std
            item["source"] = f"wangxiaoer/{live['name']}"
            item["audit_score"] = 0
            seen.add(item["url"])
            items.append(item)
            kept += 1
        live_stats[live["name"]] = kept
        print(f"  {live['name']}: {len(parsed)} 条，可归并 {kept} 条")
    return items, live_stats


def probe_candidates(items: list[dict]) -> list[dict]:
    with futures.ThreadPoolExecutor(max_workers=24) as pool:
        items = list(pool.map(build_pack.probe, items))
    alive = [it for it in items if it.get("alive") is True]
    if alive:
        with futures.ThreadPoolExecutor(max_workers=12) as pool:
            list(pool.map(build_pack.deep_probe, alive))
    return items


def select_lines(items: list[dict], existing_urls: set[str]) -> list[dict]:
    by_channel: dict[str, list[dict]] = {}
    for item in items:
        by_channel.setdefault(item["std"], []).append(item)

    selected: list[dict] = []
    for std in sorted(by_channel, key=build_pack.channel_sort_key):
        candidates = by_channel[std]
        # 只收真正拉过首个分片、且首字节不超过 1.5 秒的线。
        # alive 只代表能连上，173.208.212.130 这类中转很多是 1~11 秒才响应，
        # 收进来会被选线器当成“可用”线路，播放时表现为频繁卡顿。
        pool = [
            it for it in candidates
            if it.get("playable") is True
            and round(1000 * float(it.get("cost", 99))) <= MAX_LATENCY_MS
            and it["url"] not in existing_urls
        ]
        pool.sort(key=lambda it: (float(it.get("cost", 99)), str(it.get("source", ""))))
        selected.extend(pool[:MAX_NEW_LINES_PER_CHANNEL])
    return selected


def make_block(item: dict) -> str:
    std = item["std"]
    if std in KIDS_CHANNELS:
        group = "少儿频道"
    elif std.startswith(("CCTV", "CETV")):
        group = "央视"
    else:
        group = "卫视"
    logo = item.get("logo") or ""
    block = [extinf_line(std, display_name(std), logo, group, item)]
    block.extend(item.get("directives", []))
    block.append(item["url"])
    return "\n".join(block)


def update_line_stats(selected: list[dict]) -> None:
    path = DIST / "line-stats.json"
    payload = json.loads(path.read_text(encoding="utf-8"))
    existing = {row.get("url") for row in payload.get("lines", [])}
    for item in selected:
        if item["url"] in existing:
            continue
        payload["lines"].append({
            "channel": item["std"],
            "source": item.get("source", "wangxiaoer"),
            "url": item["url"],
            "alive": item.get("alive"),
            "playable": item.get("playable"),
            "kind": item.get("kind", ""),
            "status_code": item.get("status_code"),
            "content_type": item.get("content_type", ""),
            "latency_ms": round(1000 * float(item.get("cost", 0))),
            "error": item.get("error", ""),
        })
    rows = payload["lines"]
    payload["summary"] = {
        "total": len(rows),
        "alive": sum(1 for row in rows if row.get("alive") is True),
        "unknown": sum(1 for row in rows if row.get("alive") is None),
        "dead": sum(1 for row in rows if row.get("alive") is False),
        "playable": sum(1 for row in rows if row.get("playable") is True),
    }
    path.write_text(json.dumps(payload, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    (ASSETS / "line-stats.json").write_bytes(path.read_bytes())
    print(f"  线路明细 -> {path.relative_to(path.parents[1])}  {payload['summary']}")


def main() -> int:
    pack = DIST / "pack-cctv-satellite.m3u"
    header, blocks = load_existing(pack)
    existing_urls = {block.splitlines()[-1] for block in blocks}

    print("拉取王小二直播段…")
    items, live_stats = collect_candidates()
    print(f"  去重后 {len(items)} 条，覆盖 {len({it['std'] for it in items})} 个电视台")

    print("探测王小二线路…")
    items = probe_candidates(items)
    print(f"  存活 {sum(1 for it in items if it.get('alive') is True)} 条")

    selected = select_lines(items, existing_urls)
    existing_std = {block_std(block) for block in blocks}
    new_channels = sorted({it["std"] for it in selected} - existing_std)
    for item in selected:
        insert_block(blocks, make_block(item))

    pack.write_text("\n".join([header] + blocks) + "\n", encoding="utf-8")
    ASSETS.mkdir(parents=True, exist_ok=True)
    (ASSETS / pack.name).write_bytes(pack.read_bytes())
    update_line_stats(selected)

    print(f"  新增线路 {len(selected)} 条，覆盖 {len({it['std'] for it in selected})} 个电视台")
    print(f"  新增频道 {len(new_channels)} 个：{', '.join(new_channels) if new_channels else '无'}")
    print(f"  包内共 {len(blocks)} 条线路 / {len({block_std(b) for b in blocks})} 个频道")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
